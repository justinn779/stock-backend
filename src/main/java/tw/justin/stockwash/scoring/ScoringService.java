package tw.justin.stockwash.scoring;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.ChipMetricRepository;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.FundamentalMetricRepository;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.MacroIndicatorRepository;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.UsChipMetric;
import tw.justin.stockwash.persistence.UsChipMetricRepository;
import tw.justin.stockwash.persistence.UsFundamentalMetric;
import tw.justin.stockwash.persistence.UsFundamentalMetricRepository;
import tw.justin.stockwash.persistence.UsMacroIndicator;
import tw.justin.stockwash.persistence.UsMacroIndicatorRepository;

/**
 * 把技術面、籌碼面、基本面、總經面四個構面，各自拆成短/中/長期三個分數（-1~+1），
 * 再依每個週期不同的權重加權合成一個總分與買賣建議。
 *
 * 這是獨立於既有「投資建議」（{@link tw.justin.stockwash.signal.SignalEngineService}）的新引擎：
 * 舊的那一套是用洗價引擎的即時報價序列算技術/量化/異常三層訊號，偏「這筆報價可不可信、該不該追價」；
 * 這裡是用已經入庫的日線價格、籌碼面、基本面、總經面「標準資料」，依短中長期分別給分，
 * 回答的是「這檔標的現在適不適合買」。兩者互補，故不合併、各自保留。
 *
 * 權重矩陣（技術/籌碼/基本面/總經）：
 * 短期重技術與籌碼（當下動能與買盤）、長期重基本面與總經（評價與景氣位置）。
 * 數字在 {@link ScoreFormula}，這裡負責準備資料和說明文字。
 */
@Service
public class ScoringService {

    private final PriceHistoryRepository priceHistoryRepository;
    private final ChipMetricRepository chipMetricRepository;
    private final UsChipMetricRepository usChipMetricRepository;
    private final FundamentalMetricRepository fundamentalMetricRepository;
    private final UsFundamentalMetricRepository usFundamentalMetricRepository;
    private final MacroIndicatorRepository macroIndicatorRepository;
    private final UsMacroIndicatorRepository usMacroIndicatorRepository;

    public ScoringService(PriceHistoryRepository priceHistoryRepository, ChipMetricRepository chipMetricRepository,
            UsChipMetricRepository usChipMetricRepository, FundamentalMetricRepository fundamentalMetricRepository,
            UsFundamentalMetricRepository usFundamentalMetricRepository,
            MacroIndicatorRepository macroIndicatorRepository,
            UsMacroIndicatorRepository usMacroIndicatorRepository) {
        this.priceHistoryRepository = priceHistoryRepository;
        this.chipMetricRepository = chipMetricRepository;
        this.usChipMetricRepository = usChipMetricRepository;
        this.fundamentalMetricRepository = fundamentalMetricRepository;
        this.usFundamentalMetricRepository = usFundamentalMetricRepository;
        this.macroIndicatorRepository = macroIndicatorRepository;
        this.usMacroIndicatorRepository = usMacroIndicatorRepository;
    }

    public StandardScoreDto score(String code, String market) {
        List<PriceHistory> prices = priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc(code);
        if ("TW".equalsIgnoreCase(market)) {
            return scoreTw(new TwScoringInput(code, prices,
                    chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc(code),
                    fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code),
                    macroIndicatorRepository.findTop24ByOrderByYearMonthDesc()));
        }
        return combine(code, market, prices, chipByHorizonUs(code), fundamentalByHorizonUs(code), macroByHorizonUs(),
                StrategyParams.V1);
    }

    /** 網站其他地方（評分面板、自選股、智慧單）固定用 v1 的規則，不跟著選股策略改變。 */
    public StandardScoreDto scoreTw(TwScoringInput input) {
        return scoreTw(input, StrategyParams.V1);
    }

    /**
     * 台股評分唯一的計算入口：{@code /api/scoring} 和每日篩選都呼叫這裡，策略參數只影響短期分數。
     * 要算哪一天由呼叫端決定給哪些資料，這裡不讀資料庫，所以不會用到那天之後的資料。
     */
    public StandardScoreDto scoreTw(TwScoringInput input, StrategyParams params) {
        return combine(input.code(), "TW", input.prices(), chipByHorizonTw(input.chips()),
                fundamentalByHorizonTw(input.fundamentals()), macroByHorizonTw(input.macros()), params);
    }

    private StandardScoreDto combine(String code, String market, List<PriceHistory> prices,
            Map<String, DimensionScore> chip, Map<String, DimensionScore> fundamental,
            Map<String, DimensionScore> macro, StrategyParams params) {
        Map<String, DimensionScore> technical = technicalByHorizon(prices, params);
        Map<String, ScoreFormula.Weights> weightsByHorizon = new LinkedHashMap<>();
        weightsByHorizon.put("SHORT", ScoreFormula.shortWeights(params));
        weightsByHorizon.put("MID", ScoreFormula.MID);
        weightsByHorizon.put("LONG", ScoreFormula.LONG);

        List<HorizonScore> horizons = new ArrayList<>();
        weightsByHorizon.forEach((horizon, w) -> {
            DimensionScore t = technical.get(horizon);
            DimensionScore c = chip.get(horizon);
            DimensionScore f = fundamental.get(horizon);
            DimensionScore m = macro.get(horizon);
            BigDecimal combined = ScoreFormula.combine(w, t.score(), c.score(), f.score(), m.score());
            String action = combined.compareTo(BigDecimal.valueOf(0.3)) > 0 ? "BUY"
                    : combined.compareTo(BigDecimal.valueOf(-0.3)) < 0 ? "SELL"
                    : "HOLD";
            Map<String, BigDecimal> weights = new LinkedHashMap<>();
            weights.put("TECHNICAL", w.technical());
            weights.put("CHIP", w.chip());
            weights.put("FUNDAMENTAL", w.fundamental());
            weights.put("MACRO", w.macro());
            horizons.add(new HorizonScore(horizon, combined, action, List.of(t, c, f, m), weights));
        });
        return new StandardScoreDto(code, market.toUpperCase(), horizons,
                prices.isEmpty() ? null : prices.get(0).getTradeDate());
    }

    // ---------------------------------------------------------------- 技術面 ----

    private Map<String, DimensionScore> technicalByHorizon(List<PriceHistory> newestFirst, StrategyParams params) {
        int days = newestFirst.size();
        if (days == 0) {
            return naForAllHorizons("TECHNICAL", "尚無日線價格資料");
        }
        double[] closes = new double[days]; // 由舊到新
        for (int i = 0; i < days; i++) {
            closes[i] = newestFirst.get(days - 1 - i).getClosePrice().doubleValue();
        }
        TechnicalSnapshot last = TechnicalSnapshot.of(closes, 0, days);

        Notes shortNotes = new Notes();
        shortNotes.add(last.rsiSignal(), () -> String.format("RSI=%.1f(%s)", last.rsi14(),
                last.rsi14() > 70 ? "超買" : last.rsi14() < 30 ? "超賣" : "中性"));
        shortNotes.add(last.macdSignal(), () -> "MACD柱狀圖" + (last.macdSignal() > 0 ? "翻正" : "翻負"));
        shortNotes.add(last.ma5Signal(), () -> last.ma5Signal() > 0 ? "價格站上MA5" : "價格跌破MA5");
        DimensionScore shortScore = shortNotes.toScore(
                ScoreFormula.shortTechnical(last.rsiSignal(), last.macdSignal(), last.ma5Signal(), params),
                params.equalTechnicalWeights() ? "綜合平均" : "加權平均");

        Notes midNotes = new Notes();
        midNotes.add(last.trendSignal(), () -> last.trendSignal() > 0 ? "MA5在MA20之上（多頭排列）" : "MA5在MA20之下（空頭排列）");
        midNotes.add(last.ma20Signal(), () -> last.ma20Signal() > 0 ? "價格站上MA20" : "價格跌破MA20");
        midNotes.add(last.bollingerSignal(), () -> last.bollingerSignal() > 0 ? "觸及布林下緣"
                : last.bollingerSignal() < 0 ? "觸及布林上緣" : "布林區間內");
        DimensionScore midScore = midNotes.toScore(ScoreFormula.midTechnical(last), "綜合平均");

        int slope = Double.isNaN(last.ma20Before60Days()) ? TechnicalSnapshot.NONE
                : last.ma20() > last.ma20Before60Days() ? 1 : -1;
        double range = last.maxClose() - last.minClose();
        double position = range > 0 ? (last.close() - last.minClose()) / range : Double.NaN;
        int level = Double.isNaN(position) ? TechnicalSnapshot.NONE : position > 0.8 ? -1 : position < 0.2 ? 1 : 0;
        Notes longNotes = new Notes();
        longNotes.add(slope, () -> slope > 0 ? "MA20較60交易日前上揚" : "MA20較60交易日前下彎");
        longNotes.add(level, () -> String.format("近%d個交易日區間位階%.0f%%", days, position * 100));
        DimensionScore longScore = longNotes.toScore(ScoreFormula.average(slope, level), "綜合平均");

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", shortScore);
        result.put("MID", midScore);
        result.put("LONG", longScore);
        return result;
    }

    /**
     * 技術面的理由。每個子訊號後面標註自己的 +1/0/-1，有多個時再附上平均值，
     * 否則讀者看到「MACD柱狀圖翻正」卻發現分數是 0（被其他訊號打平），會以為文字和分數對不起來。
     */
    private static final class Notes {
        private final List<String> texts = new ArrayList<>();

        void add(int signal, Supplier<String> text) {
            if (signal != TechnicalSnapshot.NONE) {
                texts.add(text.get() + "(" + (signal > 0 ? "+1" : signal < 0 ? "-1" : "0") + ")");
            }
        }

        DimensionScore toScore(double score, String averageLabel) {
            if (texts.isEmpty()) {
                return new DimensionScore("TECHNICAL", ScoreFormula.ZERO, "資料不足");
            }
            String rationale = String.join("、", texts);
            if (texts.size() > 1) {
                rationale += String.format("，%s %.2f", averageLabel, score);
            }
            return new DimensionScore("TECHNICAL", ScoreFormula.round(score), rationale);
        }
    }

    // ---------------------------------------------------------------- 籌碼面 ----

    private Map<String, DimensionScore> chipByHorizonTw(List<ChipMetric> rows) {
        if (rows.isEmpty()) {
            return naForAllHorizons("CHIP", "尚無籌碼面資料");
        }
        ChipMetric latest = rows.get(0);
        Long latestInst = latest.getInstitutionalNetShares();
        DimensionScore shortScore = new DimensionScore("CHIP", ScoreFormula.round(ScoreFormula.shortChip(rows)),
                latestInst == null ? "尚無三大法人資料"
                        : "最新交易日三大法人合計" + (latestInst > 0 ? "買超" : latestInst < 0 ? "賣超" : "持平"));

        int midWindow = Math.min(5, rows.size());
        int midCount = ScoreFormula.chipMidCount(rows);
        double midSignal = ScoreFormula.midChip(rows);
        DimensionScore midScore = new DimensionScore("CHIP", BigDecimal.valueOf(midSignal).setScale(4, RoundingMode.HALF_UP),
                "近" + midWindow + "個交易日三大法人買超天數" + (midCount == 0 ? "無資料" : String.format("%.0f/%d", (midSignal + 1) / 2 * midCount, midCount)));

        int longWindow = Math.min(20, rows.size());
        long marginSum = 0;
        boolean hasMargin = false;
        for (int i = 0; i < longWindow; i++) {
            Long change = rows.get(i).getMarginBalanceChange();
            if (change != null) {
                marginSum += change;
                hasMargin = true;
            }
        }
        double longSignal = !hasMargin ? 0 : marginSum > 0 ? -1 : marginSum < 0 ? 1 : 0;
        DimensionScore longScore = new DimensionScore("CHIP", BigDecimal.valueOf(longSignal).setScale(4, RoundingMode.HALF_UP),
                !hasMargin ? "尚無融資餘額資料"
                        : "近" + longWindow + "個交易日融資餘額" + (marginSum > 0 ? "累計增加（籌碼浮動）" : marginSum < 0 ? "累計減少（籌碼沉澱）" : "持平"));

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", shortScore);
        result.put("MID", midScore);
        result.put("LONG", longScore);
        return result;
    }

    private Map<String, DimensionScore> chipByHorizonUs(String code) {
        List<UsChipMetric> rows = usChipMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code);
        if (rows.isEmpty()) {
            return naForAllHorizons("CHIP", "尚無內部人申報資料");
        }
        UsChipMetric latest = rows.get(0);
        Long net = latest.getInsiderNetShares();
        double signal = net == null ? 0 : Math.signum(net);
        String rationale = net == null ? "尚無內部人申報資料"
                : "近" + latest.getWindowDays() + "天內部人" + (net > 0 ? "淨買超" : net < 0 ? "淨賣超" : "持平")
                        + "（美股籌碼面僅有內部人申報這個資料粒度，短中長期暫用同一份資料）";
        DimensionScore score = new DimensionScore("CHIP", BigDecimal.valueOf(signal).setScale(4, RoundingMode.HALF_UP), rationale);

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", score);
        result.put("MID", score);
        result.put("LONG", score);
        return result;
    }

    // ---------------------------------------------------------------- 基本面 ----

    private Map<String, DimensionScore> fundamentalByHorizonTw(List<FundamentalMetric> rows) {
        if (rows.isEmpty()) {
            return naForAllHorizons("FUNDAMENTAL", "尚無基本面資料");
        }
        FundamentalMetric latest = rows.get(0);

        DimensionScore shortScore = new DimensionScore("FUNDAMENTAL", BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP), "基本面變動緩慢，短期不具判斷意義");

        BigDecimal revenueYoy = latest.getRevenueYoyPct();
        double midSignal = revenueYoy == null ? 0 : clamp(revenueYoy.doubleValue() / 20.0, -1, 1);
        DimensionScore midScore = new DimensionScore("FUNDAMENTAL", BigDecimal.valueOf(midSignal).setScale(4, RoundingMode.HALF_UP),
                revenueYoy == null ? "尚無月營收年增率資料" : String.format("月營收年增率 %.1f%%", revenueYoy.doubleValue()));

        BigDecimal pe = latest.getPeRatio();
        double peScore = pe == null ? 0 : pe.doubleValue() <= 12 ? 1 : pe.doubleValue() >= 25 ? -1
                : 1 - 2 * (pe.doubleValue() - 12) / 13.0;
        BigDecimal yieldValue = latest.getDividendYield();
        double yieldScore = yieldValue == null ? 0 : clamp((yieldValue.doubleValue() - 3) / 2.0, -1, 1);
        double longSignal = (pe == null && yieldValue == null) ? 0 : (peScore + yieldScore) / 2.0;
        String longNote = String.format("本益比%s、殖利率%s",
                pe == null ? "無資料" : pe.toPlainString(),
                yieldValue == null ? "無資料" : yieldValue.toPlainString() + "%");
        DimensionScore longScore = new DimensionScore("FUNDAMENTAL", BigDecimal.valueOf(longSignal).setScale(4, RoundingMode.HALF_UP), longNote);

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", shortScore);
        result.put("MID", midScore);
        result.put("LONG", longScore);
        return result;
    }

    private Map<String, DimensionScore> fundamentalByHorizonUs(String code) {
        List<UsFundamentalMetric> rows = usFundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code);
        if (rows.isEmpty()) {
            return naForAllHorizons("FUNDAMENTAL", "尚無基本面資料");
        }
        UsFundamentalMetric latest = rows.get(0);

        DimensionScore shortScore = new DimensionScore("FUNDAMENTAL", BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP), "基本面變動緩慢，短期不具判斷意義");

        BigDecimal revenueYoy = latest.getRevenueYoyPct();
        double midSignal = revenueYoy == null ? 0 : clamp(revenueYoy.doubleValue() / 20.0, -1, 1);
        DimensionScore midScore = new DimensionScore("FUNDAMENTAL", BigDecimal.valueOf(midSignal).setScale(4, RoundingMode.HALF_UP),
                revenueYoy == null ? "尚無營收年增率資料" : String.format("單季營收年增率 %.1f%%", revenueYoy.doubleValue()));

        BigDecimal pe = latest.getPeRatio();
        double longSignal = pe == null ? 0 : pe.doubleValue() <= 15 ? 1 : pe.doubleValue() >= 35 ? -1
                : 1 - 2 * (pe.doubleValue() - 15) / 20.0;
        DimensionScore longScore = new DimensionScore("FUNDAMENTAL", BigDecimal.valueOf(longSignal).setScale(4, RoundingMode.HALF_UP),
                pe == null ? "尚無本益比資料（無股利殖利率資料，美股基本面不列入計算）" : String.format("本益比(TTM) %.1f", pe.doubleValue()));

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", shortScore);
        result.put("MID", midScore);
        result.put("LONG", longScore);
        return result;
    }

    // ---------------------------------------------------------------- 總經面 ----

    private Map<String, DimensionScore> macroByHorizonTw(List<MacroIndicator> rows) {
        if (rows.isEmpty()) {
            return naForAllHorizons("MACRO", "尚無總經指標資料");
        }
        MacroIndicator current = rows.get(0);
        MacroIndicator prev = rows.size() > 1 ? rows.get(1) : null;
        Integer score = current.getSignalScore();
        if (score == null) {
            return naForAllHorizons("MACRO", "尚無景氣對策信號分數");
        }

        Integer prevScore = prev == null ? null : prev.getSignalScore();
        int momentum = prevScore == null ? 0 : score - prevScore;
        double shortSignal = momentum > 0 ? 1 : momentum < 0 ? -1 : 0;
        DimensionScore shortScore = new DimensionScore("MACRO", BigDecimal.valueOf(shortSignal).setScale(4, RoundingMode.HALF_UP),
                "景氣對策信號" + current.getSignalLight() + "燈(" + score + "分)，較上月" + (momentum >= 0 ? "+" : "") + momentum + "分");

        double levelSignal = clamp((27 - score) / 11.0, -1, 1);
        double midSignal = (shortSignal + levelSignal) / 2.0;
        DimensionScore midScore = new DimensionScore("MACRO", BigDecimal.valueOf(midSignal).setScale(4, RoundingMode.HALF_UP),
                "燈號分數動能與水準綜合研判");

        DimensionScore longScore = new DimensionScore("MACRO", BigDecimal.valueOf(levelSignal).setScale(4, RoundingMode.HALF_UP),
                score <= 16 ? "景氣對策信號偏低，長期逢低承接參考" : score >= 38 ? "景氣對策信號偏熱，長期留意過熱風險" : "景氣對策信號中性");

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", shortScore);
        result.put("MID", midScore);
        result.put("LONG", longScore);
        return result;
    }

    private Map<String, DimensionScore> macroByHorizonUs() {
        List<UsMacroIndicator> rows = usMacroIndicatorRepository.findTop24ByOrderByYearMonthDesc();
        if (rows.isEmpty()) {
            return naForAllHorizons("MACRO", "尚無美股總經指標資料");
        }
        UsMacroIndicator current = rows.get(0);
        UsMacroIndicator prev = rows.size() > 1 ? rows.get(1) : null;

        BigDecimal coincident = current.getCoincidentIndex();
        BigDecimal prevCoincident = prev == null ? null : prev.getCoincidentIndex();
        double shortSignal = (coincident == null || prevCoincident == null) ? 0
                : coincident.doubleValue() > prevCoincident.doubleValue() ? 1 : -1;
        DimensionScore shortScore = new DimensionScore("MACRO", BigDecimal.valueOf(shortSignal).setScale(4, RoundingMode.HALF_UP),
                (coincident == null || prevCoincident == null) ? "工業生產指數資料不足"
                        : "工業生產指數較上月" + (shortSignal > 0 ? "上升" : "下降"));

        BigDecimal spread = current.getLeadingIndex();
        double spreadSignal = spread == null ? 0 : clamp(spread.doubleValue(), -1, 1);
        double midSignal = (shortSignal + spreadSignal) / 2.0;
        DimensionScore midScore = new DimensionScore("MACRO", BigDecimal.valueOf(midSignal).setScale(4, RoundingMode.HALF_UP),
                "公債利差與工業生產動能綜合研判");

        BigDecimal unemployment = current.getUnemploymentRate();
        BigDecimal prevUnemployment = prev == null ? null : prev.getUnemploymentRate();
        double unemploymentSignal = (unemployment == null || prevUnemployment == null) ? 0
                : unemployment.doubleValue() > prevUnemployment.doubleValue() ? -1
                        : unemployment.doubleValue() < prevUnemployment.doubleValue() ? 1 : 0;
        double longSignal = (spreadSignal + unemploymentSignal) / 2.0;
        DimensionScore longScore = new DimensionScore("MACRO", BigDecimal.valueOf(longSignal).setScale(4, RoundingMode.HALF_UP),
                String.format("10Y-3M利差%s、失業率%s",
                        spread == null ? "無資料" : (spread.doubleValue() >= 0 ? "正值（未倒掛）" : "倒掛"),
                        unemploymentSignal > 0 ? "下降" : unemploymentSignal < 0 ? "上升" : "持平或無資料"));

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", shortScore);
        result.put("MID", midScore);
        result.put("LONG", longScore);
        return result;
    }

    // ---------------------------------------------------------------- 共用 ----

    private Map<String, DimensionScore> naForAllHorizons(String dimension, String rationale) {
        DimensionScore na = new DimensionScore(dimension, BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP), rationale);
        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", na);
        result.put("MID", na);
        result.put("LONG", na);
        return result;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
