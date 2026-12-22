package tw.justin.stockwash.smartorder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.ChipMetricRepository;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.FundamentalMetricRepository;
import tw.justin.stockwash.persistence.IndexPriceHistory;
import tw.justin.stockwash.persistence.IndexPriceHistoryRepository;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.MacroIndicatorRepository;
import tw.justin.stockwash.persistence.MarketChipSummary;
import tw.justin.stockwash.persistence.MarketChipSummaryRepository;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.UsChipMetric;
import tw.justin.stockwash.persistence.UsChipMetricRepository;
import tw.justin.stockwash.persistence.UsFundamentalMetric;
import tw.justin.stockwash.persistence.UsFundamentalMetricRepository;
import tw.justin.stockwash.persistence.UsMacroIndicator;
import tw.justin.stockwash.persistence.UsMacroIndicatorRepository;
import tw.justin.stockwash.price.PriceHistoryDto;
import tw.justin.stockwash.quote.QuoteView;
import tw.justin.stockwash.scoring.DimensionScore;
import tw.justin.stockwash.scoring.HorizonScore;
import tw.justin.stockwash.scoring.ScoringService;
import tw.justin.stockwash.scoring.StandardScoreDto;

/**
 * 把一條條件（指標 key + 運算子 + 門檻值）對照目前資料庫裡最新的值，算出是否成立。
 * 查不到資料（例如還沒抓過、或今天還沒更新）一律視為「不成立」，不丟例外，避免一條規則資料不全就讓整個排程掛掉。
 */
@Service
public class ConditionEvaluator {

    private static final Logger log = LoggerFactory.getLogger(ConditionEvaluator.class);
    private static final String TAIEX_CODE = "TAIEX";

    private final ChipMetricRepository chipMetricRepository;
    private final FundamentalMetricRepository fundamentalMetricRepository;
    private final UsFundamentalMetricRepository usFundamentalMetricRepository;
    private final UsChipMetricRepository usChipMetricRepository;
    private final MacroIndicatorRepository macroIndicatorRepository;
    private final UsMacroIndicatorRepository usMacroIndicatorRepository;
    private final MarketChipSummaryRepository marketChipSummaryRepository;
    private final IndexPriceHistoryRepository indexPriceHistoryRepository;
    private final PriceHistoryRepository priceHistoryRepository;
    private final ScoringService scoringService;

    public ConditionEvaluator(ChipMetricRepository chipMetricRepository,
            FundamentalMetricRepository fundamentalMetricRepository,
            UsFundamentalMetricRepository usFundamentalMetricRepository,
            UsChipMetricRepository usChipMetricRepository,
            MacroIndicatorRepository macroIndicatorRepository,
            UsMacroIndicatorRepository usMacroIndicatorRepository,
            MarketChipSummaryRepository marketChipSummaryRepository,
            IndexPriceHistoryRepository indexPriceHistoryRepository,
            PriceHistoryRepository priceHistoryRepository,
            ScoringService scoringService) {
        this.chipMetricRepository = chipMetricRepository;
        this.fundamentalMetricRepository = fundamentalMetricRepository;
        this.usFundamentalMetricRepository = usFundamentalMetricRepository;
        this.usChipMetricRepository = usChipMetricRepository;
        this.macroIndicatorRepository = macroIndicatorRepository;
        this.usMacroIndicatorRepository = usMacroIndicatorRepository;
        this.marketChipSummaryRepository = marketChipSummaryRepository;
        this.indexPriceHistoryRepository = indexPriceHistoryRepository;
        this.priceHistoryRepository = priceHistoryRepository;
        this.scoringService = scoringService;
    }

    /** 這組條件有沒有用到即時報價。 */
    public static boolean needsQuote(List<SmartOrderCondition> conditions) {
        return Arrays.stream(IndicatorKey.values()).filter(IndicatorKey::needsQuote)
                .anyMatch(key -> conditions.stream().anyMatch(c -> key.name().equals(c.indicatorKey())));
    }

    /**
     * 評估一組條件（同一個規則的隔日條件或即時條件），依 conditionLogic（AND/OR）合併。
     *
     * @param quote 所有條件共用的同一份報價，沒有就是 null，用到報價的條件都不成立
     */
    public boolean evaluateGroup(List<SmartOrderCondition> conditions, String conditionLogic, String market,
            String code, QuoteView quote) {
        if (conditions == null || conditions.isEmpty()) {
            return true;
        }
        boolean isOr = "OR".equalsIgnoreCase(conditionLogic);
        for (SmartOrderCondition condition : conditions) {
            boolean met = evaluateOne(condition, market, code, quote);
            if (isOr && met) {
                return true;
            }
            if (!isOr && !met) {
                return false;
            }
        }
        return !isOr;
    }

    private boolean evaluateOne(SmartOrderCondition condition, String market, String code, QuoteView quote) {
        IndicatorKey key;
        Operator operator;
        try {
            key = IndicatorKey.valueOf(condition.indicatorKey());
            operator = Operator.valueOf(condition.operator());
        } catch (Exception e) {
            log.warn("智慧單條件格式不明：{}", condition);
            return false;
        }

        if (key.valueType() == IndicatorKey.ValueType.STRING) {
            String current = resolveStringValue(key, market, code);
            return current != null && current.equals(condition.value());
        }

        BigDecimal current = resolveNumberValue(key, market, code, quote);
        if (current == null) {
            return false;
        }
        BigDecimal threshold;
        try {
            threshold = new BigDecimal(condition.value());
        } catch (NumberFormatException e) {
            return false;
        }
        int cmp = current.compareTo(threshold);
        return switch (operator) {
            case GTE -> cmp >= 0;
            case LTE -> cmp <= 0;
            case GT -> cmp > 0;
            case LT -> cmp < 0;
            case EQ -> cmp == 0;
        };
    }

    /** 判斷時的實際值，給通知文字使用；拿不到或不認得的條件是 null。 */
    public String currentValue(SmartOrderCondition condition, String market, String code, QuoteView quote) {
        try {
            IndicatorKey key = IndicatorKey.valueOf(condition.indicatorKey());
            if (key.valueType() == IndicatorKey.ValueType.STRING) {
                return resolveStringValue(key, market, code);
            }
            BigDecimal value = resolveNumberValue(key, market, code, quote);
            return value == null ? null
                    : value.setScale(Math.min(Math.max(value.scale(), 0), 4), java.math.RoundingMode.HALF_UP)
                            .stripTrailingZeros().toPlainString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String resolveStringValue(IndicatorKey key, String market, String code) {
        if (key == IndicatorKey.MACRO_TW_SIGNAL_LIGHT) {
            return latestMacroIndicator().map(MacroIndicator::getSignalLight).orElse(null);
        }
        return null;
    }

    private BigDecimal resolveNumberValue(IndicatorKey key, String market, String code, QuoteView quote) {
        return switch (key) {
            case CHIP_INSTITUTIONAL_NET -> toDecimal(latestChip(code).map(ChipMetric::getInstitutionalNetShares));
            case CHIP_FOREIGN_NET -> toDecimal(latestChip(code).map(ChipMetric::getForeignNetShares));
            case CHIP_MARGIN_BALANCE -> toDecimal(latestChip(code).map(ChipMetric::getMarginBalance));
            case CHIP_MARGIN_BALANCE_CHANGE -> toDecimal(latestChip(code).map(ChipMetric::getMarginBalanceChange));
            case CHIP_SHORT_BALANCE -> toDecimal(latestChip(code).map(ChipMetric::getShortBalance));
            case US_CHIP_INSIDER_NET -> toDecimal(latestUsChip(code).map(UsChipMetric::getInsiderNetShares));
            case FUND_PE_RATIO -> resolvePeRatio(market, code);
            case FUND_DIVIDEND_YIELD -> latestFundamental(code).map(FundamentalMetric::getDividendYield).orElse(null);
            case FUND_REVENUE_YOY -> resolveRevenueYoy(market, code);
            case MACRO_TW_SIGNAL_LIGHT -> null; // 字串型指標，走 resolveStringValue()，不會真的從這裡取值
            case SCORE_TECHNICAL_SHORT -> dimensionScore(market, code, "SHORT", "TECHNICAL");
            case SCORE_TECHNICAL_MID -> dimensionScore(market, code, "MID", "TECHNICAL");
            case SCORE_TECHNICAL_LONG -> dimensionScore(market, code, "LONG", "TECHNICAL");
            case SCORE_CHIP_SHORT -> dimensionScore(market, code, "SHORT", "CHIP");
            case SCORE_CHIP_MID -> dimensionScore(market, code, "MID", "CHIP");
            case SCORE_CHIP_LONG -> dimensionScore(market, code, "LONG", "CHIP");
            case SCORE_FUNDAMENTAL_SHORT -> dimensionScore(market, code, "SHORT", "FUNDAMENTAL");
            case SCORE_FUNDAMENTAL_MID -> dimensionScore(market, code, "MID", "FUNDAMENTAL");
            case SCORE_FUNDAMENTAL_LONG -> dimensionScore(market, code, "LONG", "FUNDAMENTAL");
            case SCORE_MACRO_SHORT -> dimensionScore(market, code, "SHORT", "MACRO");
            case SCORE_MACRO_MID -> dimensionScore(market, code, "MID", "MACRO");
            case SCORE_MACRO_LONG -> dimensionScore(market, code, "LONG", "MACRO");
            case PRICE_LAST -> livePrice(quote);
            case PRICE_CHANGE_PCT -> quote == null ? null : quote.changePct();
            case PRICE_VS_MA5 -> priceMinusMa(quote, code, "MA5");
            case PRICE_VS_MA10 -> priceMinusMa(quote, code, "MA10");
            case PRICE_VS_MA20 -> priceMinusMa(quote, code, "MA20");
            case RSI14 -> latestTechnical(code).map(PriceHistoryDto::rsi14).orElse(null);
            case MACD_HIST -> latestTechnical(code).map(PriceHistoryDto::macdHist).orElse(null);
            case BOLL_UPPER_DIFF -> priceMinusMa(quote, code, "BOLL_UPPER");
            case BOLL_LOWER_DIFF -> priceMinusMa(quote, code, "BOLL_LOWER");
            case VOLUME_RATIO -> volumeRatio(code);
            case MACRO_TW_SIGNAL_SCORE -> latestMacroIndicator().map(MacroIndicator::getSignalScore)
                    .map(BigDecimal::valueOf).orElse(null);
            case MACRO_TW_LEADING_INDEX -> latestMacroIndicator().map(MacroIndicator::getLeadingIndex).orElse(null);
            case MACRO_US_RATE_SPREAD -> latestUsMacroIndicator().map(UsMacroIndicator::getLeadingIndex).orElse(null);
            case MACRO_US_UNEMPLOYMENT -> latestUsMacroIndicator().map(UsMacroIndicator::getUnemploymentRate)
                    .orElse(null);
            case MACRO_US_INDUSTRIAL_PRODUCTION -> latestUsMacroIndicator().map(UsMacroIndicator::getCoincidentIndex)
                    .orElse(null);
            case MARKET_CHIP_FOREIGN_NET -> toDecimal(latestMarketChipSummary().map(MarketChipSummary::getForeignNetShares));
            case MARKET_CHIP_MARGIN_TOTAL -> toDecimal(latestMarketChipSummary().map(MarketChipSummary::getMarginBalanceTotal));
            case INDEX_PRICE_LAST -> latestIndexClose();
            case INDEX_VS_MA_MONTH -> indexPriceMinusMa(20);
            case INDEX_VS_MA_QUARTER -> indexPriceMinusMa(60);
            case INDEX_VS_MA_YEAR -> indexPriceMinusMa(240);
            case INDEX_BIAS_YEAR -> indexBiasYear();
            case INDEX_VOLATILITY -> indexVolatility();
        };
    }

    // ---------- 個股資料來源 ----------

    private Optional<ChipMetric> latestChip(String code) {
        List<ChipMetric> list = chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc(code);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private Optional<UsChipMetric> latestUsChip(String code) {
        List<UsChipMetric> list = usChipMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private Optional<FundamentalMetric> latestFundamental(String code) {
        List<FundamentalMetric> list = fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private Optional<UsFundamentalMetric> latestUsFundamental(String code) {
        List<UsFundamentalMetric> list = usFundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private BigDecimal resolvePeRatio(String market, String code) {
        if ("US".equalsIgnoreCase(market)) {
            return latestUsFundamental(code).map(UsFundamentalMetric::getPeRatio).orElse(null);
        }
        return latestFundamental(code).map(FundamentalMetric::getPeRatio).orElse(null);
    }

    private BigDecimal resolveRevenueYoy(String market, String code) {
        if ("US".equalsIgnoreCase(market)) {
            return latestUsFundamental(code).map(UsFundamentalMetric::getRevenueYoyPct).orElse(null);
        }
        return latestFundamental(code).map(FundamentalMetric::getRevenueYoyPct).orElse(null);
    }

    private BigDecimal dimensionScore(String market, String code, String horizon, String dimension) {
        try {
            StandardScoreDto dto = scoringService.score(code, market);
            for (HorizonScore h : dto.horizons()) {
                if (!h.horizon().equals(horizon)) {
                    continue;
                }
                for (DimensionScore d : h.dimensions()) {
                    if (d.dimension().equals(dimension)) {
                        return d.score();
                    }
                }
            }
            return null;
        } catch (Exception e) {
            log.warn("智慧單：計算 {} {} {} 評分失敗：{}", code, horizon, dimension, e.getMessage());
            return null;
        }
    }

    private static BigDecimal livePrice(QuoteView quote) {
        return quote == null ? null : quote.price();
    }

    /** 把最新一天的技術指標（用收盤價算）取出來；不嘗試把今天的即時價塞進序列重算，先用昨收為準的簡化版。 */
    private Optional<PriceHistoryDto> latestTechnical(String code) {
        List<PriceHistory> descending = priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc(code);
        if (descending.isEmpty()) {
            return Optional.empty();
        }
        List<PriceHistory> ascending = new ArrayList<>(descending);
        Collections.reverse(ascending);
        List<PriceHistoryDto> dtos = PriceHistoryDto.fromSeries(ascending);
        return dtos.isEmpty() ? Optional.empty() : Optional.of(dtos.get(dtos.size() - 1));
    }

    private BigDecimal priceMinusMa(QuoteView quote, String code, String which) {
        BigDecimal live = livePrice(quote);
        Optional<PriceHistoryDto> dto = latestTechnical(code);
        if (live == null || dto.isEmpty()) {
            return null;
        }
        BigDecimal ma = switch (which) {
            case "MA5" -> dto.get().ma5();
            case "MA10" -> dto.get().ma10();
            case "MA20" -> dto.get().ma20();
            case "BOLL_UPPER" -> dto.get().bbUpper();
            case "BOLL_LOWER" -> dto.get().bbLower();
            default -> null;
        };
        return ma == null ? null : live.subtract(ma);
    }

    private BigDecimal volumeRatio(String code) {
        List<PriceHistory> descending = priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc(code);
        if (descending.size() < 20 || descending.get(0).getVolume() == null) {
            return null;
        }
        long sum = 0;
        int count = 0;
        for (int i = 0; i < 20 && i < descending.size(); i++) {
            Long v = descending.get(i).getVolume();
            if (v != null) {
                sum += v;
                count++;
            }
        }
        if (count == 0) {
            return null;
        }
        double avg = (double) sum / count;
        if (avg == 0) {
            return null;
        }
        return BigDecimal.valueOf(descending.get(0).getVolume() / avg).setScale(4, RoundingMode.HALF_UP);
    }

    // ---------- 大盤/總經資料來源 ----------

    private Optional<MacroIndicator> latestMacroIndicator() {
        List<MacroIndicator> list = macroIndicatorRepository.findTop24ByOrderByYearMonthDesc();
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private Optional<UsMacroIndicator> latestUsMacroIndicator() {
        List<UsMacroIndicator> list = usMacroIndicatorRepository.findTop24ByOrderByYearMonthDesc();
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private Optional<MarketChipSummary> latestMarketChipSummary() {
        List<MarketChipSummary> list = marketChipSummaryRepository.findTop30ByMarketOrderByTradeDateDesc("TW");
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private List<IndexPriceHistory> indexHistoryAscending() {
        List<IndexPriceHistory> descending = indexPriceHistoryRepository
                .findTop300ByIndexCodeOrderByTradeDateDesc(TAIEX_CODE);
        List<IndexPriceHistory> ascending = new ArrayList<>(descending);
        Collections.reverse(ascending);
        return ascending;
    }

    private BigDecimal latestIndexClose() {
        List<IndexPriceHistory> ascending = indexHistoryAscending();
        return ascending.isEmpty() ? null : ascending.get(ascending.size() - 1).getClosePrice();
    }

    private BigDecimal indexPriceMinusMa(int period) {
        List<IndexPriceHistory> ascending = indexHistoryAscending();
        if (ascending.size() < period) {
            return null;
        }
        BigDecimal last = ascending.get(ascending.size() - 1).getClosePrice();
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = ascending.size() - period; i < ascending.size(); i++) {
            sum = sum.add(ascending.get(i).getClosePrice());
        }
        BigDecimal ma = sum.divide(BigDecimal.valueOf(period), 4, RoundingMode.HALF_UP);
        return last.subtract(ma);
    }

    private BigDecimal indexBiasYear() {
        List<IndexPriceHistory> ascending = indexHistoryAscending();
        if (ascending.size() < 240) {
            return null;
        }
        BigDecimal last = ascending.get(ascending.size() - 1).getClosePrice();
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = ascending.size() - 240; i < ascending.size(); i++) {
            sum = sum.add(ascending.get(i).getClosePrice());
        }
        BigDecimal ma = sum.divide(BigDecimal.valueOf(240), 6, RoundingMode.HALF_UP);
        if (ma.signum() == 0) {
            return null;
        }
        return last.subtract(ma).divide(ma, 6, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100));
    }

    /** 近20日日報酬的標準差，年化（乘以 sqrt(252)）。 */
    private BigDecimal indexVolatility() {
        List<IndexPriceHistory> ascending = indexHistoryAscending();
        if (ascending.size() < 21) {
            return null;
        }
        int n = ascending.size();
        double[] returns = new double[20];
        for (int i = 0; i < 20; i++) {
            double prev = ascending.get(n - 21 + i).getClosePrice().doubleValue();
            double curr = ascending.get(n - 20 + i).getClosePrice().doubleValue();
            returns[i] = prev == 0 ? 0 : Math.log(curr / prev);
        }
        double mean = 0;
        for (double r : returns) {
            mean += r;
        }
        mean /= returns.length;
        double variance = 0;
        for (double r : returns) {
            variance += (r - mean) * (r - mean);
        }
        variance /= returns.length;
        double dailyStdDev = Math.sqrt(variance);
        double annualized = dailyStdDev * Math.sqrt(252) * 100;
        return BigDecimal.valueOf(annualized).setScale(4, RoundingMode.HALF_UP);
    }

    private BigDecimal toDecimal(Optional<Long> value) {
        return value.map(BigDecimal::valueOf).orElse(null);
    }
}
