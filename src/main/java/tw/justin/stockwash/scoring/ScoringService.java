package tw.justin.stockwash.scoring;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import tw.justin.stockwash.price.PriceHistoryDto;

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
 */
@Service
public class ScoringService {

    private static final List<String> HORIZONS = List.of("SHORT", "MID", "LONG");

    private static final Map<String, double[]> WEIGHTS = Map.of(
            // {technical, chip, fundamental, macro}
            "SHORT", new double[] { 0.50, 0.30, 0.05, 0.15 },
            "MID", new double[] { 0.30, 0.30, 0.20, 0.20 },
            "LONG", new double[] { 0.15, 0.10, 0.40, 0.35 });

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
        return combine(code, market, prices, chipByHorizonUs(code), fundamentalByHorizonUs(code), macroByHorizonUs());
    }

    /**
     * 台股評分唯一的計算入口：{@code /api/scoring} 和每日篩選都呼叫這裡。
     * 要算哪一天由呼叫端決定給哪些資料，這裡不讀資料庫，所以不會用到那天之後的資料。
     */
    public StandardScoreDto scoreTw(TwScoringInput input) {
        return combine(input.code(), "TW", input.prices(), chipByHorizonTw(input.chips()),
                fundamentalByHorizonTw(input.fundamentals()), macroByHorizonTw(input.macros()));
    }

    private StandardScoreDto combine(String code, String market, List<PriceHistory> prices,
            Map<String, DimensionScore> chip, Map<String, DimensionScore> fundamental,
            Map<String, DimensionScore> macro) {
        Map<String, DimensionScore> technical = technicalByHorizon(prices);

        List<HorizonScore> horizons = new ArrayList<>();
        for (String horizon : HORIZONS) {
            double[] w = WEIGHTS.get(horizon);
            DimensionScore t = technical.get(horizon);
            DimensionScore c = chip.get(horizon);
            DimensionScore f = fundamental.get(horizon);
            DimensionScore m = macro.get(horizon);

            BigDecimal combined = t.score().multiply(BigDecimal.valueOf(w[0]))
                    .add(c.score().multiply(BigDecimal.valueOf(w[1])))
                    .add(f.score().multiply(BigDecimal.valueOf(w[2])))
                    .add(m.score().multiply(BigDecimal.valueOf(w[3])))
                    .setScale(4, RoundingMode.HALF_UP);
            String action = combined.compareTo(BigDecimal.valueOf(0.3)) > 0 ? "BUY"
                    : combined.compareTo(BigDecimal.valueOf(-0.3)) < 0 ? "SELL"
                    : "HOLD";
            Map<String, BigDecimal> weights = new LinkedHashMap<>();
            weights.put("TECHNICAL", BigDecimal.valueOf(w[0]));
            weights.put("CHIP", BigDecimal.valueOf(w[1]));
            weights.put("FUNDAMENTAL", BigDecimal.valueOf(w[2]));
            weights.put("MACRO", BigDecimal.valueOf(w[3]));
            horizons.add(new HorizonScore(horizon, combined, action, List.of(t, c, f, m), weights));
        }
        return new StandardScoreDto(code, market.toUpperCase(), horizons,
                prices.isEmpty() ? null : prices.get(0).getTradeDate());
    }

    // ---------------------------------------------------------------- 技術面 ----

    private Map<String, DimensionScore> technicalByHorizon(List<PriceHistory> newestFirst) {
        List<PriceHistory> raw = new ArrayList<>(newestFirst);
        Collections.reverse(raw);
        if (raw.isEmpty()) {
            return naForAllHorizons("TECHNICAL", "尚無日線價格資料");
        }
        List<PriceHistoryDto> series = PriceHistoryDto.fromSeries(raw);
        PriceHistoryDto last = series.get(series.size() - 1);

        List<Double> shortSignals = new ArrayList<>();
        List<String> shortNotes = new ArrayList<>();
        if (last.rsi14() != null) {
            double rsi = last.rsi14().doubleValue();
            double signal = rsi > 70 ? -1 : rsi < 30 ? 1 : 0;
            shortSignals.add(signal);
            shortNotes.add(String.format("RSI=%.1f(%s)", rsi, rsi > 70 ? "超買" : rsi < 30 ? "超賣" : "中性"));
        }
        if (last.macdHist() != null) {
            double signal = last.macdHist().doubleValue() > 0 ? 1 : -1;
            shortSignals.add(signal);
            shortNotes.add("MACD柱狀圖" + (signal > 0 ? "翻正" : "翻負"));
        }
        if (last.ma5() != null && last.close() != null) {
            double signal = last.close().doubleValue() > last.ma5().doubleValue() ? 1 : -1;
            shortSignals.add(signal);
            shortNotes.add(signal > 0 ? "價格站上MA5" : "價格跌破MA5");
        }
        DimensionScore shortScore = buildScore("TECHNICAL", shortSignals, shortNotes);

        List<Double> midSignals = new ArrayList<>();
        List<String> midNotes = new ArrayList<>();
        if (last.ma5() != null && last.ma20() != null) {
            double signal = last.ma5().doubleValue() > last.ma20().doubleValue() ? 1 : -1;
            midSignals.add(signal);
            midNotes.add(signal > 0 ? "MA5在MA20之上（多頭排列）" : "MA5在MA20之下（空頭排列）");
        }
        if (last.ma20() != null && last.close() != null) {
            double signal = last.close().doubleValue() > last.ma20().doubleValue() ? 1 : -1;
            midSignals.add(signal);
            midNotes.add(signal > 0 ? "價格站上MA20" : "價格跌破MA20");
        }
        if (last.bbUpper() != null && last.bbLower() != null && last.close() != null) {
            double close = last.close().doubleValue();
            double signal = close >= last.bbUpper().doubleValue() ? -1
                    : close <= last.bbLower().doubleValue() ? 1 : 0;
            midSignals.add(signal);
            midNotes.add(signal > 0 ? "觸及布林下緣" : signal < 0 ? "觸及布林上緣" : "布林區間內");
        }
        DimensionScore midScore = buildScore("TECHNICAL", midSignals, midNotes);

        List<Double> longSignals = new ArrayList<>();
        List<String> longNotes = new ArrayList<>();
        int lookback = 60;
        if (series.size() > lookback && last.ma20() != null) {
            PriceHistoryDto past = series.get(series.size() - 1 - lookback);
            if (past.ma20() != null) {
                double signal = last.ma20().doubleValue() > past.ma20().doubleValue() ? 1 : -1;
                longSignals.add(signal);
                longNotes.add(signal > 0 ? "MA20較60交易日前上揚" : "MA20較60交易日前下彎");
            }
        }
        double minClose = Double.MAX_VALUE;
        double maxClose = -Double.MAX_VALUE;
        for (PriceHistoryDto bar : series) {
            if (bar.close() == null) {
                continue;
            }
            double c = bar.close().doubleValue();
            minClose = Math.min(minClose, c);
            maxClose = Math.max(maxClose, c);
        }
        if (last.close() != null && maxClose > minClose) {
            double position = (last.close().doubleValue() - minClose) / (maxClose - minClose);
            double signal = position > 0.8 ? -1 : position < 0.2 ? 1 : 0;
            longSignals.add(signal);
            longNotes.add(String.format("近%d個交易日區間位階%.0f%%", series.size(), position * 100));
        }
        DimensionScore longScore = buildScore("TECHNICAL", longSignals, longNotes);

        Map<String, DimensionScore> result = new LinkedHashMap<>();
        result.put("SHORT", shortScore);
        result.put("MID", midScore);
        result.put("LONG", longScore);
        return result;
    }

    // ---------------------------------------------------------------- 籌碼面 ----

    private Map<String, DimensionScore> chipByHorizonTw(List<ChipMetric> rows) {
        if (rows.isEmpty()) {
            return naForAllHorizons("CHIP", "尚無籌碼面資料");
        }
        ChipMetric latest = rows.get(0);
        Long latestInst = latest.getInstitutionalNetShares();
        double shortSignal = latestInst == null ? 0 : Math.signum(latestInst);
        DimensionScore shortScore = new DimensionScore("CHIP", BigDecimal.valueOf(shortSignal).setScale(4, RoundingMode.HALF_UP),
                latestInst == null ? "尚無三大法人資料"
                        : "最新交易日三大法人合計" + (latestInst > 0 ? "買超" : latestInst < 0 ? "賣超" : "持平"));

        int midWindow = Math.min(5, rows.size());
        double midSum = 0;
        int midCount = 0;
        for (int i = 0; i < midWindow; i++) {
            Long inst = rows.get(i).getInstitutionalNetShares();
            if (inst != null) {
                midSum += Math.signum(inst);
                midCount++;
            }
        }
        double midSignal = midCount == 0 ? 0 : midSum / midCount;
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

    /**
     * 把多個 -1/0/+1 子訊號平均成一個分數。曾經發生過說明文字只是把每個訊號的描述接起來，
     * 沒有標出各自的正負貢獻，導致讀者看到「MACD柱狀圖翻正」卻發現分數是 0（其實是被其他訊號打平），
     * 誤以為分數跟文字對不起來。現在每個子訊號後面會標註自己的 +1/0/-1，並在有多個子訊號時
     * 附上「綜合平均」字樣，分數跟文字就能對得起來。
     */
    private DimensionScore buildScore(String dimension, List<Double> signals, List<String> notes) {
        if (signals.isEmpty()) {
            return new DimensionScore(dimension, BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP), "資料不足");
        }
        double avg = signals.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        List<String> annotated = new ArrayList<>();
        for (int i = 0; i < notes.size(); i++) {
            double s = signals.get(i);
            String sign = s > 0 ? "+1" : s < 0 ? "-1" : "0";
            annotated.add(notes.get(i) + "(" + sign + ")");
        }
        String rationale = String.join("、", annotated);
        if (signals.size() > 1) {
            rationale += String.format("，綜合平均 %.2f", avg);
        }
        return new DimensionScore(dimension, BigDecimal.valueOf(avg).setScale(4, RoundingMode.HALF_UP), rationale);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
