package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.scoring.TwScoringInput;
import tw.justin.stockwash.screener.EligibilityService;

/**
 * 補齊最近 {@link #SNAPSHOT_DAYS} 個交易日的快照（BE3）。
 * <p>
 * 主機的 heap 約 128 MB，所以一次只算 {@link #CHUNK_DAYS} 天，算完就存，中斷時已存的不必重算。每一段分兩步讀：
 * <ol>
 * <li>全部股票的成交金額與當天的開高低收（欄位少），算出每天的資格，以及最近 61 個交易日內曾符合的股票；</li>
 * <li>只有需要的股票（約 900 檔）依股票分批讀 240 個交易日的日線和法人，算出指標與分數。</li>
 * </ol>
 * 算法和 004 的 {@code BacktestLoader} 相同：股票範圍是 {@code stock_listing}（含已下市），
 * 成交金額是最近 20 個交易日的合計，當天沒有成交的不列入。
 */
@Service
public class SnapshotBuilder {

    /** 250 個選股日，加上資料日（最後一個選股日的隔天要用它的價格）。 */
    public static final int SNAPSHOT_DAYS = 251;
    /** 持有中要判斷條件反轉：最長持有 60 天，加上買進前一晚。 */
    static final int RECENT_DAYS = 61;
    static final int CHUNK_DAYS = 20;
    /** 指標最多用到 180 筆日線；多讀 60 個交易日，停牌過的股票也大多夠用。 */
    static final int HISTORY_TRADING_DAYS = TwScoringInput.PRICE_ROWS + 60;
    private static final int BATCH = 50;
    private static final String UNIVERSE = "code IN (SELECT code FROM stock_listing)";

    private static final Logger log = LoggerFactory.getLogger(SnapshotBuilder.class);

    /** @param built 這次算好的天數；missing 還缺的天數（被停止或受限而沒算的） */
    public record Result(int built, int missing) {
    }

    private final JdbcTemplate jdbc;
    private final MarketDataStore marketData;
    private final SnapshotStore store;
    /** 正式環境是 {@link #SNAPSHOT_DAYS}；QA 縮小試算天數時跟著縮小（試算天數 + 1）。 */
    private final int snapshotDays;

    public SnapshotBuilder(JdbcTemplate jdbc, MarketDataStore marketData, SnapshotStore store,
            MyStrategyProperties properties) {
        this.jdbc = jdbc;
        this.marketData = marketData;
        this.store = store;
        this.snapshotDays = properties.trialDays() + 1;
    }

    /** 要湊滿幾天的快照（試算天數 + 1）。 */
    public int snapshotDays() {
        return snapshotDays;
    }

    /** 由舊到新，最後一天是資料日。 */
    public List<LocalDate> targetDays(LocalDate dataDate) {
        List<LocalDate> days = new ArrayList<>(marketData.tradingDays(dataDate, snapshotDays));
        Collections.reverse(days);
        return days;
    }

    public List<LocalDate> missingDays(LocalDate dataDate) {
        List<LocalDate> targets = targetDays(dataDate);
        if (targets.isEmpty()) {
            return List.of();
        }
        Set<LocalDate> existing = new HashSet<>(store.currentDates(targets.get(0), targets.get(targets.size() - 1)));
        return targets.stream().filter(d -> !existing.contains(d)).toList();
    }

    /**
     * @param maxDays  最多算幾天，從最新的開始；晚上不大量補算時傳 1
     * @param cancelled 每一段開始前、每一批股票之間檢查
     */
    public Result buildMissing(LocalDate dataDate, int maxDays, BooleanSupplier cancelled) {
        List<LocalDate> missing = missingDays(dataDate);
        List<LocalDate> todo = missing.subList(Math.max(0, missing.size() - maxDays), missing.size());
        List<LocalDate> calendar = new ArrayList<>(marketData.tradingDays(dataDate,
                snapshotDays + HISTORY_TRADING_DAYS));
        Collections.reverse(calendar);
        int built = 0;
        for (int from = 0; from < todo.size(); from += CHUNK_DAYS) {
            if (cancelled.getAsBoolean()) {
                break;
            }
            List<LocalDate> chunk = todo.subList(from, Math.min(todo.size(), from + CHUNK_DAYS));
            List<DailySnapshot> snapshots = build(chunk, calendar, cancelled);
            if (snapshots == null) {
                break;
            }
            snapshots.forEach(store::save);
            built += snapshots.size();
        }
        int pruned = store.prune();
        log.info("試算快照：缺 {} 天，這次算好 {} 天，刪除過期 {} 天", missing.size(), built, pruned);
        return new Result(built, missing.size() - built);
    }

    /** 一檔股票在第一步讀到的資料。 */
    private static final class Series {
        final List<LocalDate> dates = new ArrayList<>();
        final List<Long> turnovers = new ArrayList<>();
        long rowsBefore;
        /** 交易日在 calendar 的位置 → 是否符合資格 */
        final Set<Integer> eligible = new HashSet<>();
    }

    /** @return null 代表被停止 */
    List<DailySnapshot> build(List<LocalDate> chunk, List<LocalDate> calendar, BooleanSupplier cancelled) {
        Map<LocalDate, Integer> index = new HashMap<>();
        for (int i = 0; i < calendar.size(); i++) {
            index.put(calendar.get(i), i);
        }
        LocalDate first = chunk.get(0);
        LocalDate last = chunk.get(chunk.size() - 1);
        int firstIndex = index.get(first);
        LocalDate lightStart = calendar.get(Math.max(0, firstIndex - RECENT_DAYS - EligibilityService.TURNOVER_DAYS));
        LocalDate fullStart = calendar.get(Math.max(0, firstIndex - HISTORY_TRADING_DAYS));
        Set<LocalDate> chunkDays = new HashSet<>(chunk);

        // 第一步：全部股票的成交金額，和這一段每天的開高低收
        Map<String, Series> series = new TreeMap<>();
        Map<LocalDate, List<DailySnapshot.Bar>> bars = new HashMap<>();
        long[] rows = new long[1];
        jdbc.query("SELECT code, COUNT(*) FROM price_history WHERE " + UNIVERSE + " AND trade_date < ? GROUP BY code",
                rs -> {
                    series.computeIfAbsent(rs.getString(1), k -> new Series()).rowsBefore = rs.getLong(2);
                }, lightStart);
        jdbc.query("SELECT code, trade_date, open_price, high_price, low_price, close_price, turnover FROM price_history "
                + "WHERE " + UNIVERSE + " AND trade_date BETWEEN ? AND ? ORDER BY code, trade_date", rs -> {
                    rows[0]++;
                    String code = rs.getString(1);
                    LocalDate date = rs.getObject(2, LocalDate.class);
                    Series s = series.computeIfAbsent(code, k -> new Series());
                    s.dates.add(date);
                    s.turnovers.add(rs.getLong(7));
                    if (chunkDays.contains(date)) {
                        BigDecimal open = rs.getBigDecimal(3);
                        bars.computeIfAbsent(date, k -> new ArrayList<>()).add(open == null
                                ? new DailySnapshot.Bar(code, null, null, null, null)
                                : new DailySnapshot.Bar(code, open, rs.getBigDecimal(4), rs.getBigDecimal(5),
                                        rs.getBigDecimal(6)));
                    }
                }, lightStart, last);
        Map<LocalDate, Set<String>> needed = new HashMap<>();
        for (Map.Entry<String, Series> e : series.entrySet()) {
            markEligible(e.getValue(), index, calendar);
            for (LocalDate day : chunk) {
                int at = index.get(day);
                if (!e.getValue().dates.contains(day)) {
                    continue;
                }
                if (e.getValue().eligible.contains(at) || recentlyEligible(e.getValue(), at)) {
                    needed.computeIfAbsent(day, k -> new TreeSet<>()).add(e.getKey());
                }
            }
        }

        // 第二步：需要的股票分批讀完整的日線與法人
        List<String> codes = needed.values().stream().flatMap(Set::stream).distinct().sorted().toList();
        Map<LocalDate, List<DailySnapshot.Stock>> stocks = new HashMap<>();
        for (int from = 0; from < codes.size(); from += BATCH) {
            if (cancelled.getAsBoolean()) {
                return null;
            }
            List<String> batch = codes.subList(from, Math.min(codes.size(), from + BATCH));
            rows[0] += loadAndCalculate(batch, fullStart, last, chunk, index, needed, series, stocks);
        }
        log.info("試算快照 {}～{}：讀取 {} 列，計算 {} 檔", first, last, rows[0], codes.size());
        List<DailySnapshot> result = new ArrayList<>();
        for (LocalDate day : chunk) {
            List<DailySnapshot.Stock> dayStocks = new ArrayList<>(stocks.getOrDefault(day, List.of()));
            dayStocks.sort((a, b) -> a.code().compareTo(b.code()));
            List<DailySnapshot.Bar> dayBars = new ArrayList<>(bars.getOrDefault(day, List.of()));
            dayBars.sort((a, b) -> a.code().compareTo(b.code()));
            result.add(new DailySnapshot(day, dayStocks, dayBars));
        }
        return result;
    }

    private static void markEligible(Series s, Map<LocalDate, Integer> index, List<LocalDate> calendar) {
        for (int i = 0; i < s.dates.size(); i++) {
            Integer at = index.get(s.dates.get(i));
            if (at == null) {
                continue; // 只有一個市場完成的日子，每日選股也不會在那天產生清單
            }
            long historyDays = s.rowsBefore + i + 1;
            LocalDate turnoverFrom = calendar.get(Math.max(0, at - (EligibilityService.TURNOVER_DAYS - 1)));
            long turnover = 0;
            for (int j = i; j >= 0 && !s.dates.get(j).isBefore(turnoverFrom); j--) {
                turnover += s.turnovers.get(j);
            }
            if (EligibilityService.isEligible((int) Math.min(Integer.MAX_VALUE, historyDays), turnover)) {
                s.eligible.add(at);
            }
        }
    }

    private static boolean recentlyEligible(Series s, int at) {
        for (int k = at - RECENT_DAYS; k < at; k++) {
            if (s.eligible.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private long loadAndCalculate(List<String> batch, LocalDate fullStart, LocalDate last, List<LocalDate> chunk,
            Map<LocalDate, Integer> index, Map<LocalDate, Set<String>> needed, Map<String, Series> series,
            Map<LocalDate, List<DailySnapshot.Stock>> stocks) {
        Map<String, List<SnapshotCalculator.Bar>> bars = new HashMap<>();
        Map<String, List<ChipMetric>> chips = new HashMap<>();
        String in = " WHERE code IN (" + String.join(",", Collections.nCopies(batch.size(), "?"))
                + ") AND trade_date BETWEEN ? AND ? ORDER BY code, trade_date DESC";
        List<Object> args = new ArrayList<>(batch);
        args.add(fullStart);
        args.add(last);
        long[] rows = new long[1];
        jdbc.query("SELECT code, trade_date, open_price, high_price, low_price, close_price, volume, turnover "
                + "FROM price_history" + in, rs -> {
                    rows[0]++;
                    String code = rs.getString(1);
                    bars.computeIfAbsent(code, k -> new ArrayList<>()).add(new SnapshotCalculator.Bar(
                            new PriceHistory(code, rs.getObject(2, LocalDate.class), rs.getBigDecimal(3),
                                    rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6),
                                    rs.getObject(7, Long.class), Instant.EPOCH),
                            rs.getLong(8)));
                }, args.toArray());
        jdbc.query("SELECT code, trade_date, foreign_net_shares, institutional_net_shares FROM chip_metric" + in, rs -> {
            rows[0]++;
            String code = rs.getString(1);
            chips.computeIfAbsent(code, k -> new ArrayList<>()).add(new ChipMetric(code,
                    rs.getObject(2, LocalDate.class), rs.getObject(3, Long.class), null, null,
                    rs.getObject(4, Long.class), null, null, null, null, Instant.EPOCH));
        }, args.toArray());
        for (String code : batch) {
            List<SnapshotCalculator.Bar> history = bars.getOrDefault(code, List.of()); // 由新到舊
            List<ChipMetric> codeChips = chips.getOrDefault(code, List.of());
            for (LocalDate day : chunk) {
                if (!needed.getOrDefault(day, Set.of()).contains(code)) {
                    continue;
                }
                int at = positionOf(history, day);
                if (at < 0) {
                    continue;
                }
                int chipAt = 0;
                while (chipAt < codeChips.size() && codeChips.get(chipAt).getTradeDate().isAfter(day)) {
                    chipAt++;
                }
                boolean eligible = series.get(code).eligible.contains(index.get(day));
                stocks.computeIfAbsent(day, k -> new ArrayList<>()).add(SnapshotCalculator.stock(code, eligible,
                        history.subList(at, history.size()), codeChips.subList(chipAt, codeChips.size())));
            }
        }
        return rows[0];
    }

    private static int positionOf(List<SnapshotCalculator.Bar> newestFirst, LocalDate day) {
        for (int i = 0; i < newestFirst.size(); i++) {
            LocalDate d = newestFirst.get(i).price().getTradeDate();
            if (d.equals(day)) {
                return i;
            }
            if (d.isBefore(day)) {
                return -1;
            }
        }
        return -1;
    }
}
