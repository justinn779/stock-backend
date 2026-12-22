package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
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
 * <p>
 * 尚未接進 {@link StrategyDataService}：要先補上「可用的條件」需要的數值，並用真實資料量過時間與記憶體。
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

    private static DailySnapshot.Stock stock(String code, boolean eligible, List<Bar> history, List<ChipMetric> chips) {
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
                PriceMath.expectedMovePct(prices));
    }

    private static List<ChipMetric> chipsUpTo(List<ChipMetric> chips, LocalDate date) {
        if (chips == null) {
            return List.of();
        }
        return chips.stream().filter(c -> !c.getTradeDate().isAfter(date))
                .sorted(Comparator.comparing(ChipMetric::getTradeDate).reversed()).toList();
    }
}
