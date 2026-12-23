package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.scoring.ScoreFormula;
import tw.justin.stockwash.scoring.TechnicalSnapshot;
import tw.justin.stockwash.scoring.TwScoringInput;
import tw.justin.stockwash.screener.EligibilityService;
import tw.justin.stockwash.screener.PriceMath;

/**
 * 算出某一天的 {@link DailySnapshot}（BE3）。算法和 004 的 {@code BacktestLoader}／{@code Observation} 相同，
 * 用同一批共用程式，v1 的試算才會和回測逐筆一致。只看得到那一天（含）以前的列，之後加入的資料不影響結果。
 */
public final class SnapshotCalculator {

    /** 一檔股票的日線，含成交金額。 */
    public record Bar(PriceHistory price, long turnover) {
    }

    private SnapshotCalculator() {
    }

    /**
     * @param date            快照日
     * @param turnoverFrom    往前第 20 個交易日（含），算資格的成交金額用
     * @param bars            每檔的日線，順序不拘；晚於快照日的列會被忽略
     * @param chips           每檔的法人資料，順序不拘；晚於快照日的列會被忽略
     * @param recentlyEligible 最近 61 個交易日內曾符合資格的代號，當天不符合也要保留
     */
    public static DailySnapshot calculate(LocalDate date, LocalDate turnoverFrom, Map<String, List<Bar>> bars,
            Map<String, List<ChipMetric>> chips, Set<String> recentlyEligible) {
        List<DailySnapshot.Stock> stocks = new ArrayList<>();
        List<DailySnapshot.Bar> dayBars = new ArrayList<>();
        for (String code : bars.keySet().stream().sorted().toList()) {
            List<Bar> history = bars.get(code).stream().filter(b -> !b.price().getTradeDate().isAfter(date))
                    .sorted(Comparator.comparing((Bar b) -> b.price().getTradeDate()).reversed()).toList();
            if (history.isEmpty() || !history.get(0).price().getTradeDate().equals(date)) {
                continue; // 當天沒有成交
            }
            PriceHistory today = history.get(0).price();
            dayBars.add(new DailySnapshot.Bar(code, today.getOpenPrice(), today.getHighPrice(), today.getLowPrice(),
                    today.getClosePrice()));
            int historyDays = history.size();
            long turnover = 0;
            for (Bar b : history) {
                if (b.price().getTradeDate().isBefore(turnoverFrom)) {
                    break;
                }
                turnover += b.turnover();
            }
            boolean eligible = EligibilityService.isEligible(historyDays, turnover);
            if (!eligible && !recentlyEligible.contains(code)) {
                continue;
            }
            stocks.add(stock(code, eligible, history, chipsUpTo(chips.get(code), date)));
        }
        return new DailySnapshot(date, stocks, dayBars);
    }

    /**
     * 一檔股票在某一天的資料。
     *
     * @param history 由新到舊，第一筆是當天；只會用到最近 180 筆
     * @param chips   由新到舊，日期都不晚於當天
     */
    public static DailySnapshot.Stock stock(String code, boolean eligible, List<Bar> history, List<ChipMetric> chips) {
        int historyDays = history.size();
        int rows = Math.min(historyDays, TwScoringInput.PRICE_ROWS);
        double[] closes = new double[historyDays]; // 由舊到新
        for (int i = 0; i < historyDays; i++) {
            closes[historyDays - 1 - i] = history.get(i).price().getClosePrice().doubleValue();
        }
        TechnicalSnapshot technical = TechnicalSnapshot.of(closes, historyDays - rows, historyDays);
        List<PriceHistory> prices = history.subList(0, rows).stream().map(Bar::price).toList();
        BigDecimal mid = ScoreFormula.combine(ScoreFormula.MID, ScoreFormula.round(ScoreFormula.midTechnical(technical)),
                ScoreFormula.round(ScoreFormula.midChip(chips)), ScoreFormula.ZERO, ScoreFormula.ZERO);
        Long netShares = chips.isEmpty() ? null : chips.get(0).getInstitutionalNetShares();
        return new DailySnapshot.Stock(code, eligible, technical.rsiSignal(), technical.macdSignal(),
                technical.ma5Signal(), (int) ScoreFormula.shortChip(chips), mid,
                PriceMath.institutionalRatio(netShares, prices.get(0).getClosePrice(), history.get(0).turnover()),
                PriceMath.expectedMovePct(prices), values(history, closes, technical, chips));
    }

    private static double[] values(List<Bar> history, double[] closes, TechnicalSnapshot t, List<ChipMetric> chips) {
        double[] v = DailySnapshot.noValues();
        PriceHistory today = history.get(0).price();
        ChipMetric chip = chips.isEmpty() || !chips.get(0).getTradeDate().equals(today.getTradeDate()) ? null
                : chips.get(0);
        if (chip != null) {
            v[SnapshotValue.INSTITUTIONAL_NET.ordinal()] = orNaN(chip.getInstitutionalNetShares());
            v[SnapshotValue.FOREIGN_NET.ordinal()] = orNaN(chip.getForeignNetShares());
        }
        v[SnapshotValue.TECHNICAL_MID.ordinal()] = ScoreFormula.round(ScoreFormula.midTechnical(t)).doubleValue();
        v[SnapshotValue.TECHNICAL_LONG.ordinal()] = ScoreFormula.round(ScoreFormula.longTechnical(t)).doubleValue();
        v[SnapshotValue.CHIP_MID.ordinal()] = ScoreFormula.round(ScoreFormula.midChip(chips)).doubleValue();
        double close = t.close();
        v[SnapshotValue.VS_MA5.ordinal()] = diff(close, t.ma5());
        v[SnapshotValue.VS_MA10.ordinal()] = diff(close, ma(closes, 10));
        v[SnapshotValue.VS_MA20.ordinal()] = diff(close, t.ma20());
        v[SnapshotValue.RSI14.ordinal()] = t.rsi14();
        v[SnapshotValue.MACD_HIST.ordinal()] = t.macdHist();
        v[SnapshotValue.BOLL_UPPER_DIFF.ordinal()] = diff(close, t.bbUpper());
        v[SnapshotValue.BOLL_LOWER_DIFF.ordinal()] = diff(close, t.bbLower());
        v[SnapshotValue.VOLUME_RATIO.ordinal()] = volumeRatio(history);
        v[SnapshotValue.PREV_CLOSE.ordinal()] = history.size() > 1
                ? history.get(1).price().getClosePrice().doubleValue() : Double.NaN;
        return v;
    }

    private static double orNaN(Long value) {
        return value == null ? Double.NaN : value;
    }

    /** 兩者都先是 4 位小數，相減後再四捨五入一次，避免浮點誤差讓「剛好相等」的條件不成立。 */
    private static double diff(double close, double line) {
        return Double.isNaN(line) ? Double.NaN
                : BigDecimal.valueOf(close).subtract(BigDecimal.valueOf(line)).setScale(4, RoundingMode.HALF_UP)
                        .doubleValue();
    }

    /** 最近 n 日收盤平均，四捨五入到 4 位，和 {@code PriceHistoryDto} 相同。 */
    private static double ma(double[] oldestFirst, int n) {
        if (oldestFirst.length < n) {
            return Double.NaN;
        }
        double sum = 0;
        for (int i = oldestFirst.length - n; i < oldestFirst.length; i++) {
            sum += oldestFirst[i];
        }
        return BigDecimal.valueOf(sum / n).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    /** 和智慧單的量比相同：至少 20 筆，當日量 ÷ 最近 20 筆（含當日）有量的平均。 */
    private static double volumeRatio(List<Bar> history) {
        Long today = history.get(0).price().getVolume();
        if (history.size() < 20 || today == null) {
            return Double.NaN;
        }
        long sum = 0;
        int count = 0;
        for (int i = 0; i < 20; i++) {
            Long v = history.get(i).price().getVolume();
            if (v != null) {
                sum += v;
                count++;
            }
        }
        double avg = count == 0 ? 0 : (double) sum / count;
        return avg == 0 ? Double.NaN
                : BigDecimal.valueOf(today / avg).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private static List<ChipMetric> chipsUpTo(List<ChipMetric> chips, LocalDate date) {
        if (chips == null) {
            return List.of();
        }
        return chips.stream().filter(c -> !c.getTradeDate().isAfter(date))
                .sorted(Comparator.comparing(ChipMetric::getTradeDate).reversed()).toList();
    }
}
