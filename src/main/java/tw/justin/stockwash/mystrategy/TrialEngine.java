package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import tw.justin.stockwash.scoring.ScoreFormula;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.screener.PriceMath;
import tw.justin.stockwash.screener.SignalSelector;

/**
 * 我的策略的試算（BE4）。輸入是由舊到新的快照，第一天到倒數第二天是選股日，最後一天是資料日。
 * 選股日 D 晚上決定，D 的下一個交易日執行，每天依序：
 * <ol>
 * <li>開盤賣出：前一晚判斷為條件反轉、或之前該賣而沒賣成的。</li>
 * <li>開盤買進：前一晚的名單，偏多第 1 名、偏空第 1 名、偏多第 2 名……；已經持有的跳過，不遞補；滿了就停止。</li>
 * <li>盤中：停損、停利，買進當天也要檢查；同一天兩者都碰到算停損；開盤就已越過用開盤價。</li>
 * <li>收盤：持有天數到了用收盤價賣出，買進當天算第 1 天。</li>
 * <li>晚上：判斷條件反轉，並選出下一批。</li>
 * </ol>
 * 選股、分數、目標價與停損價的四捨五入都和 004 相同；單筆報酬率的算法也相同，不受股數影響。
 * 持有期間遇到除權息等事件，之後的價格乘上累計還原係數；技術指標仍用未還原股價。計算不使用亂數。
 */
public final class TrialEngine {

    public enum ExitReason {
        TAKE_PROFIT, STOP_LOSS, MAX_HOLDING, SCORE_WEAK, CONDITION_FAILED, DELISTED
    }

    public enum TradeStatus {
        CLOSED, OPEN, NO_TRADE, LIMIT_LOCKED, NO_CASH
    }

    /** api.md 的 {@code TrialTrade}（少了名稱，由 API 層補上）。沒有買進時買賣欄位都是 null。 */
    public record TradeRecord(LocalDate dataDate, Direction direction, int rank, String code, BigDecimal shortScore,
            BigDecimal midScore, TradeStatus status, LocalDate entryDate, BigDecimal entryPrice, Long shares,
            Double amount, BigDecimal targetPrice, BigDecimal stopPrice, LocalDate exitDate, BigDecimal exitPrice,
            ExitReason exitReason, Double adjustmentFactor, Integer holdingDays, BigDecimal netReturnPct,
            Double profit) {
    }

    /** @param benchmarkValue 沒有指數資料時是 null */
    public record DailyValue(LocalDate date, double value, Double benchmarkValue) {
    }

    /**
     * @param from 第一個選股日；to 最後一個計算損益的交易日（資料日）
     */
    public record Outcome(LocalDate from, LocalDate to, double finalValue, List<TradeRecord> trades,
            List<DailyValue> daily, Map<ExitReason, Integer> exitCounts, int noTrade, int limitLocked, int noCash) {
    }

    /** 漲跌停：整天只有一個價格，而且比前一日參考價漲（跌）這麼多以上。 */
    static final BigDecimal LIMIT_PCT = new BigDecimal("9.5");
    /** 現金少於預定金額的這個比例就不買。 */
    static final double MIN_CASH_RATIO = 0.2;

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int SCALE = 16;

    private record Pick(Direction direction, int rank, DailySnapshot.Stock stock, BigDecimal shortScore)
            implements SignalSelector.Ranked {
        @Override
        public String code() {
            return stock.code();
        }

        @Override
        public BigDecimal midScore() {
            return stock.midScore();
        }

        @Override
        public BigDecimal institutionalRatio() {
            return stock.institutionalRatio() == null ? BigDecimal.ZERO : stock.institutionalRatio();
        }
    }

    private static final class Position {
        final Pick pick;
        final LocalDate dataDate;
        final int entryIndex;
        final LocalDate entryDate;
        final BigDecimal entry;
        final long shares;
        final double amount;
        final BigDecimal target;
        final BigDecimal stop;
        ExitReason pending;
        /** 最後一次有成交時，還原後的收盤價 */
        BigDecimal lastAdjustedClose;
        double lastFactor = 1;

        Position(Pick pick, LocalDate dataDate, int entryIndex, LocalDate entryDate, BigDecimal entry, long shares,
                BigDecimal target, BigDecimal stop) {
            this.pick = pick;
            this.dataDate = dataDate;
            this.entryIndex = entryIndex;
            this.entryDate = entryDate;
            this.entry = entry;
            this.shares = shares;
            this.amount = entry.doubleValue() * shares;
            this.target = target;
            this.stop = stop;
            this.lastAdjustedClose = entry;
        }

        String code() {
            return pick.code();
        }

        boolean isLong() {
            return pick.direction().isLong();
        }
    }

    private final TrialDays days;
    private final AdjustmentFactors factors;
    private final Map<LocalDate, BigDecimal> benchmark;
    private final BigDecimal costPct;
    private final TrialSpec spec;
    /** 只保留當天解開的快照。 */
    private DailySnapshot today;
    private final Map<String, DailySnapshot.Bar> bars = new HashMap<>();
    private final Map<String, DailySnapshot.Stock> stocks = new HashMap<>();
    private final Map<String, Integer> lastTraded;
    private final Map<String, BigDecimal> lastClose = new HashMap<>();
    private final Map<String, Position> positions = new LinkedHashMap<>();
    private final List<TradeRecord> trades = new ArrayList<>();
    private final Map<ExitReason, Integer> exitCounts = new EnumMap<>(ExitReason.class);
    private double cash;
    private int noTrade;
    private int limitLocked;
    private int noCash;

    private TrialEngine(TrialDays days, AdjustmentFactors factors, Map<LocalDate, BigDecimal> benchmark,
            BigDecimal costPct, TrialSpec spec) {
        this.days = days;
        this.factors = factors;
        this.benchmark = benchmark;
        this.costPct = costPct;
        this.spec = spec;
        this.lastTraded = days.lastTraded();
        for (ExitReason r : ExitReason.values()) {
            exitCounts.put(r, 0);
        }
    }

    private void load(int t) {
        today = days.get(t);
        bars.clear();
        stocks.clear();
        for (DailySnapshot.Bar b : today.bars()) {
            if (b.traded()) {
                bars.put(b.code(), b);
            }
        }
        today.stocks().forEach(s -> stocks.put(s.code(), s));
    }

    /**
     * @param days      由舊到新，至少 2 天
     * @param benchmark 含股利的大盤指數，依日期
     * @param cancelled 每天開始前檢查，true 就丟出 {@link CancellationException}
     */
    public static Outcome run(List<DailySnapshot> days, AdjustmentFactors factors, Map<LocalDate, BigDecimal> benchmark,
            BigDecimal costPct, TrialSpec spec, BooleanSupplier cancelled) {
        return run(TrialDays.of(days), factors, benchmark, costPct, spec, cancelled);
    }

    public static Outcome run(TrialDays days, AdjustmentFactors factors, Map<LocalDate, BigDecimal> benchmark,
            BigDecimal costPct, TrialSpec spec, BooleanSupplier cancelled) {
        if (days.size() < 2) {
            throw new IllegalArgumentException("試算至少需要 2 天的快照");
        }
        return new TrialEngine(days, factors, benchmark, costPct, spec).simulate(cancelled);
    }

    /** 某一天選出的一檔（007-3 今天的選股用）。 */
    public record Selected(Direction direction, int rank, DailySnapshot.Stock stock, BigDecimal shortScore) {
    }

    /**
     * 只用一天的快照選股，和試算每天晚上的選股是同一段程式（back.md BE11）。
     * 順序是偏多第 1 名、偏空第 1 名、偏多第 2 名……。
     */
    public static List<Selected> selectOn(DailySnapshot day, AdjustmentFactors factors, TrialSpec spec) {
        TrialEngine engine = new TrialEngine(TrialDays.of(List.of(day)), factors, Map.of(), BigDecimal.ZERO, spec);
        engine.load(0);
        return engine.select(0).stream().map(p -> new Selected(p.direction(), p.rank(), p.stock(), p.shortScore()))
                .toList();
    }

    private Outcome simulate(BooleanSupplier cancelled) {
        cash = spec.principal();
        List<DailyValue> daily = new ArrayList<>();
        BigDecimal base = benchmark.get(days.date(0));
        daily.add(new DailyValue(days.date(0), spec.principal(), base == null ? null : (double) spec.principal()));
        load(0);
        rememberCloses(0);
        List<Pick> picks = select(0);
        BigDecimal lastIndex = base;
        for (int t = 1; t < days.size(); t++) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException("試算被要求停止");
            }
            double previousTotal = daily.get(daily.size() - 1).value();
            load(t);
            sellPendingAtOpen(t);
            closeDelisted(t);
            buy(t, picks, previousTotal);
            checkStops(t);
            sellAtMaxHolding(t);
            double total = cash;
            for (Position p : positions.values()) {
                total += value(p, mark(p, t));
            }
            BigDecimal index = benchmark.get(days.date(t));
            lastIndex = index != null ? index : lastIndex;
            Double bench = base == null || lastIndex == null ? null
                    : lastIndex.multiply(BigDecimal.valueOf(spec.principal())).divide(base, 6, RoundingMode.HALF_UP)
                            .doubleValue();
            daily.add(new DailyValue(days.date(t), total, bench));
            rememberCloses(t);
            if (t < days.size() - 1) {
                flagReversals(t);
                picks = select(t);
            }
        }
        int last = days.size() - 1;
        for (Position p : positions.values()) {
            BigDecimal net = netReturn(p, p.lastAdjustedClose);
            trades.add(record(p, TradeStatus.OPEN, null, null, null, last, net));
        }
        trades.sort((a, b) -> {
            int c = a.dataDate().compareTo(b.dataDate());
            if (c != 0) {
                return c;
            }
            c = Integer.compare(a.rank(), b.rank());
            return c != 0 ? c : a.direction().compareTo(b.direction());
        });
        return new Outcome(days.date(0), days.date(last), daily.get(daily.size() - 1).value(), trades,
                daily, exitCounts, noTrade, limitLocked, noCash);
    }

    // ---------------------------------------------------------------- 選股與反轉 ----

    private BigDecimal shortScore(DailySnapshot.Stock s) {
        return ScoreFormula.combine(ScoreFormula.shortWeights(spec.score()),
                ScoreFormula.round(ScoreFormula.shortTechnical(s.rsi(), s.macd(), s.ma5(), spec.score())),
                ScoreFormula.round(s.chip()), ScoreFormula.ZERO, ScoreFormula.ZERO);
    }

    /** 條件全部（AND）或任一（OR）成立；沒有條件時一律成立。 */
    boolean conditionsPass(DailySnapshot.Stock s, int t) {
        if (!spec.hasConditions()) {
            return true;
        }
        DailySnapshot.Bar bar = bars.get(s.code());
        double close = bar == null ? Double.NaN : bar.close().doubleValue();
        double factor = factors.on(s.code(), days.date(t));
        boolean and = spec.logic() == TrialSpec.Logic.AND;
        for (TrialSpec.Condition c : spec.conditions()) {
            boolean ok = c.operator().test(c.key().value(s, close, factor), c.value().doubleValue());
            if (and && !ok) {
                return false;
            }
            if (!and && ok) {
                return true;
            }
        }
        return and;
    }

    /** 偏多第 1 名、偏空第 1 名、偏多第 2 名……的順序。 */
    private List<Pick> select(int t) {
        List<List<Pick>> byDirection = new ArrayList<>();
        for (Direction direction : spec.directions()) {
            List<Pick> candidates = new ArrayList<>();
            for (DailySnapshot.Stock s : today.stocks()) {
                if (!s.eligible()) {
                    continue;
                }
                BigDecimal score = shortScore(s);
                if (SignalSelector.passes(direction, score, spec.score().entryThreshold()) && conditionsPass(s, t)) {
                    candidates.add(new Pick(direction, 0, s, score));
                }
            }
            List<Pick> chosen = SignalSelector.select(direction, candidates, spec.score().entryThreshold(),
                    spec.picksPerDirection());
            List<Pick> ranked = new ArrayList<>();
            for (int i = 0; i < chosen.size(); i++) {
                Pick p = chosen.get(i);
                ranked.add(new Pick(direction, i + 1, p.stock(), p.shortScore()));
            }
            byDirection.add(ranked);
        }
        List<Pick> order = new ArrayList<>();
        for (int rank = 0; rank < spec.picksPerDirection(); rank++) {
            for (List<Pick> list : byDirection) {
                if (rank < list.size()) {
                    order.add(list.get(rank));
                }
            }
        }
        return order;
    }

    private void flagReversals(int t) {
        for (Position p : positions.values()) {
            if (p.pending != null) {
                continue;
            }
            DailySnapshot.Stock s = stocks.get(p.code());
            if (s == null) {
                continue; // 當天沒有成交，無法判斷
            }
            if (spec.scoreWeakens()) {
                int sign = shortScore(s).signum();
                if (p.isLong() ? sign <= 0 : sign >= 0) {
                    p.pending = ExitReason.SCORE_WEAK;
                    continue;
                }
            }
            if (spec.conditionsFail() && !conditionsPass(s, t)) {
                p.pending = ExitReason.CONDITION_FAILED;
            }
        }
    }

    // ---------------------------------------------------------------- 買進 ----

    private void buy(int t, List<Pick> picks, double previousTotal) {
        LocalDate date = days.date(t);
        LocalDate dataDate = days.date(t - 1);
        List<Pick> toBuy = picks.stream().filter(p -> !positions.containsKey(p.code())).toList();
        int free = spec.maxPositions() - positions.size();
        double meanAbs = toBuy.stream().limit(Math.max(0, free)).mapToDouble(p -> p.shortScore().abs().doubleValue())
                .average().orElse(0);
        for (Pick pick : toBuy) {
            if (positions.size() >= spec.maxPositions()) {
                break;
            }
            DailySnapshot.Bar bar = bars.get(pick.code());
            if (bar == null) {
                noTrade++;
                trades.add(skipped(dataDate, pick, TradeStatus.NO_TRADE));
                continue;
            }
            if (spec.skipLimitLocked() && locked(pick.code(), bar, t, pick.direction().isLong())) {
                limitLocked++;
                trades.add(skipped(dataDate, pick, TradeStatus.LIMIT_LOCKED));
                continue;
            }
            double planned = switch (spec.allocation()) {
                case EQUAL -> previousTotal / spec.maxPositions();
                case SCORE_WEIGHTED -> meanAbs == 0 ? 0
                        : previousTotal / spec.maxPositions() * pick.shortScore().abs().doubleValue() / meanAbs;
                case FIXED -> spec.amountPerStock();
            };
            double budget = Math.min(planned, cash);
            BigDecimal open = bar.open();
            long shares = (long) Math.floor(budget / open.doubleValue());
            if (planned <= 0 || budget < planned * MIN_CASH_RATIO || shares < 1) {
                noCash++;
                trades.add(skipped(dataDate, pick, TradeStatus.NO_CASH));
                continue;
            }
            BigDecimal move = pick.stock().expectedMovePct();
            BigDecimal target = spec.takeProfit() == null || move == null ? null
                    : PriceMath.target(pick.direction(), open, spec.takeProfit().movePct(move));
            BigDecimal stop = spec.stopLoss() == null || move == null ? null
                    : PriceMath.stop(pick.direction(), open, spec.stopLoss().movePct(move));
            Position p = new Position(pick, dataDate, t, date, open, shares, target, stop);
            cash -= p.amount;
            positions.put(p.code(), p);
        }
    }

    /**
     * 整天只有一個價格，而且往不利的方向漲跌停：
     * {@code againstUp} 為 true 時是漲停（買不到偏多、平不了偏空），false 時是跌停。
     */
    private boolean locked(String code, DailySnapshot.Bar bar, int t, boolean againstUp) {
        BigDecimal close = bar.close();
        if (bar.open().compareTo(close) != 0 || bar.high().compareTo(close) != 0 || bar.low().compareTo(close) != 0) {
            return false;
        }
        BigDecimal previous = lastClose.get(code);
        if (previous == null) {
            return false;
        }
        double factor = factors.on(code, days.date(t));
        BigDecimal reference = previous.divide(BigDecimal.valueOf(factor), 12, RoundingMode.HALF_UP);
        BigDecimal pct = close.subtract(reference).multiply(HUNDRED).divide(reference, 12, RoundingMode.HALF_UP);
        return againstUp ? pct.compareTo(LIMIT_PCT) >= 0 : pct.compareTo(LIMIT_PCT.negate()) <= 0;
    }

    /** 賣出被鎖死：偏多遇到跌停、偏空遇到漲停。 */
    private boolean cannotSell(Position p, DailySnapshot.Bar bar, int t) {
        return spec.skipLimitLocked() && locked(p.code(), bar, t, !p.isLong());
    }

    // ---------------------------------------------------------------- 賣出 ----

    private void sellPendingAtOpen(int t) {
        for (Position p : new ArrayList<>(positions.values())) {
            if (p.pending == null) {
                continue;
            }
            DailySnapshot.Bar bar = bars.get(p.code());
            if (bar == null || cannotSell(p, bar, t)) {
                continue;
            }
            double f = factor(p, t);
            close(p, t, p.pending, bar.open(), adjusted(bar.open(), f));
        }
    }

    /** 之後不再有成交（下市）：用最後一個收盤價賣出。 */
    private void closeDelisted(int t) {
        for (Position p : new ArrayList<>(positions.values())) {
            int lastIndex = lastTraded.getOrDefault(p.code(), -1);
            if (t > lastIndex && lastIndex < days.size() - 1) {
                BigDecimal raw = lastClose.get(p.code());
                close(p, lastIndex, ExitReason.DELISTED, raw, adjusted(raw, factor(p, lastIndex)));
            }
        }
    }

    private void checkStops(int t) {
        for (Position p : new ArrayList<>(positions.values())) {
            if (p.pending != null) {
                continue;
            }
            DailySnapshot.Bar bar = bars.get(p.code());
            if (bar == null) {
                continue;
            }
            double f = factor(p, t);
            BigDecimal open = adjusted(bar.open(), f);
            BigDecimal high = adjusted(bar.high(), f);
            BigDecimal low = adjusted(bar.low(), f);
            Direction d = p.pick.direction();
            ExitReason reason = null;
            BigDecimal exit = null;
            if (p.stop != null && PriceMath.hitsStop(d, p.stop, open, open)) {
                reason = ExitReason.STOP_LOSS;
                exit = open;
            } else if (p.target != null && PriceMath.hitsTarget(d, p.target, open, open)) {
                reason = ExitReason.TAKE_PROFIT;
                exit = open;
            } else if (p.stop != null && PriceMath.hitsStop(d, p.stop, high, low)) {
                reason = ExitReason.STOP_LOSS;
                exit = p.stop;
            } else if (p.target != null && PriceMath.hitsTarget(d, p.target, high, low)) {
                reason = ExitReason.TAKE_PROFIT;
                exit = p.target;
            }
            if (reason == null) {
                continue;
            }
            if (cannotSell(p, bar, t)) {
                p.pending = reason;
                continue;
            }
            close(p, t, reason, exit.divide(BigDecimal.valueOf(f), 4, RoundingMode.HALF_UP), exit);
        }
    }

    private void sellAtMaxHolding(int t) {
        for (Position p : new ArrayList<>(positions.values())) {
            if (p.pending != null || t - p.entryIndex + 1 < spec.maxHoldingDays()) {
                continue;
            }
            DailySnapshot.Bar bar = bars.get(p.code());
            if (bar == null || cannotSell(p, bar, t)) {
                p.pending = ExitReason.MAX_HOLDING; // 停牌期間也算天數；下一個可以成交的開盤賣出
                continue;
            }
            close(p, t, ExitReason.MAX_HOLDING, bar.close(), adjusted(bar.close(), factor(p, t)));
        }
    }

    private void close(Position p, int t, ExitReason reason, BigDecimal rawExit, BigDecimal adjustedExit) {
        BigDecimal net = netReturn(p, adjustedExit);
        cash += value(p, net);
        positions.remove(p.code());
        exitCounts.merge(reason, 1, Integer::sum);
        trades.add(record(p, TradeStatus.CLOSED, days.date(t), rawExit, reason, t, net));
    }

    // ---------------------------------------------------------------- 計算 ----

    private double factor(Position p, int t) {
        double f = factors.between(p.code(), p.entryDate, days.date(t));
        p.lastFactor = f;
        return f;
    }

    /** 還原後的價格保留 8 位小數（原始價格是 4 位），避免浮點係數造成 1e-14 的誤差。 */
    private static BigDecimal adjusted(BigDecimal raw, double factor) {
        return factor == 1.0 ? raw : raw.multiply(BigDecimal.valueOf(factor)).setScale(8, RoundingMode.HALF_UP);
    }

    /** 和 004 的 {@code Trade.judge} 相同：漲跌 × 100 ÷ 買進價（16 位）− 成本。 */
    private BigDecimal netReturn(Position p, BigDecimal adjustedExit) {
        BigDecimal gain = p.isLong() ? adjustedExit.subtract(p.entry) : p.entry.subtract(adjustedExit);
        return gain.multiply(HUNDRED).divide(p.entry, SCALE, RoundingMode.HALF_UP).subtract(costPct);
    }

    /** 持股淨值 = 買進金額 ×（1 + 淨報酬率），最低是 0。 */
    private static double value(Position p, BigDecimal net) {
        return Math.max(0, p.amount * (1 + net.doubleValue() / 100));
    }

    /** 收盤時的淨報酬率；當天沒有成交就用最後一次的收盤價。 */
    private BigDecimal mark(Position p, int t) {
        DailySnapshot.Bar bar = bars.get(p.code());
        if (bar != null) {
            p.lastAdjustedClose = adjusted(bar.close(), factor(p, t));
        }
        return netReturn(p, p.lastAdjustedClose);
    }

    private void rememberCloses(int t) {
        bars.forEach((code, bar) -> lastClose.put(code, bar.close()));
    }

    private TradeRecord skipped(LocalDate dataDate, Pick pick, TradeStatus status) {
        return new TradeRecord(dataDate, pick.direction(), pick.rank(), pick.code(), pick.shortScore(),
                pick.stock().midScore(), status, null, null, null, null, null, null, null, null, null, null, null,
                null, null);
    }

    private TradeRecord record(Position p, TradeStatus status, LocalDate exitDate, BigDecimal exitPrice,
            ExitReason reason, int t, BigDecimal net) {
        double value = value(p, net);
        return new TradeRecord(p.dataDate, p.pick.direction(), p.pick.rank(), p.code(), p.pick.shortScore(),
                p.pick.stock().midScore(), status, p.entryDate, p.entry, p.shares, p.amount, p.target, p.stop,
                exitDate, exitPrice, reason, p.lastFactor, t - p.entryIndex + 1, net, value - p.amount);
    }
}
