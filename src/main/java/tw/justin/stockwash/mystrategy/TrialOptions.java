package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * api.md 的 {@code Options}（back.md BE10）：預設值、範圍、可用的條件。前端的範圍、名稱、單位、預設值都從這裡取，不寫死。
 * 範圍和 {@link TrialInput} 的檢查一致（測試會確認預設值本身能通過檢查）。名稱另外寫，不沿用智慧單（那邊是盤中價）。
 */
public final class TrialOptions {

    public record Range(String field, BigDecimal min, BigDecimal max, BigDecimal step) {
    }

    public record Indicator(String key, String group, String label, String unit, String description, BigDecimal min,
            BigDecimal max, BigDecimal step) {
    }

    public record Options(Map<String, Object> defaults, List<Range> ranges, List<Indicator> indicators,
            int maxConditions, List<String> operators) {
    }

    public static final long DEFAULT_PRINCIPAL = 100_000;

    private TrialOptions() {
    }

    public static Options options() {
        return new Options(defaults(), ranges(), indicators(), TrialInput.MAX_CONDITIONS,
                List.of("GT", "GTE", "LT", "LTE"));
    }

    /** 預設策略：分數用標準權重（v1）、只做偏多、沒有條件、停利 10%、停損 5%、最多持有 10 天、平均分配最多 5 檔。 */
    static Map<String, Object> defaults() {
        Map<String, Object> score = new LinkedHashMap<>();
        score.put("rsiWeight", 2);
        score.put("macdWeight", 2);
        score.put("ma5Weight", 2);
        score.put("technicalWeight", new BigDecimal("0.5"));
        score.put("entryThreshold", new BigDecimal("0.3"));
        Map<String, Object> conditions = new LinkedHashMap<>();
        conditions.put("logic", "AND");
        conditions.put("items", List.of());
        Map<String, Object> exit = new LinkedHashMap<>();
        exit.put("takeProfit", Map.of("mode", "PCT", "value", BigDecimal.TEN));
        exit.put("stopLoss", Map.of("mode", "PCT", "value", BigDecimal.valueOf(5)));
        exit.put("maxHoldingDays", 10);
        exit.put("scoreWeakens", true);
        exit.put("conditionsFail", false);
        Map<String, Object> allocation = new LinkedHashMap<>();
        allocation.put("mode", "EQUAL");
        allocation.put("amountPerStock", null);
        allocation.put("maxPositions", 5);
        Map<String, Object> strategy = new LinkedHashMap<>();
        strategy.put("score", score);
        strategy.put("direction", "LONG");
        strategy.put("conditions", conditions);
        strategy.put("exit", exit);
        strategy.put("allocation", allocation);
        strategy.put("picksPerDirection", 5);
        strategy.put("skipLimitLocked", true);
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("principal", DEFAULT_PRINCIPAL);
        defaults.put("strategy", strategy);
        return defaults;
    }

    static List<Range> ranges() {
        List<Range> r = new ArrayList<>();
        r.add(range("principal", TrialInput.MIN_PRINCIPAL, TrialInput.MAX_PRINCIPAL, "1"));
        for (String w : List.of("rsiWeight", "macdWeight", "ma5Weight")) {
            r.add(range("strategy.score." + w, 0, 4, "1"));
        }
        r.add(range("strategy.score.technicalWeight", "0", "0.80", "0.05"));
        r.add(range("strategy.score.entryThreshold", "0.05", "0.75", "0.05"));
        r.add(range("strategy.exit.takeProfit.PCT", "0.5", "100", "0.1"));
        r.add(range("strategy.exit.takeProfit.ATR", "0.1", "10", "0.1"));
        r.add(range("strategy.exit.stopLoss.PCT", "0.5", "50", "0.1"));
        r.add(range("strategy.exit.stopLoss.ATR", "0.1", "10", "0.1"));
        r.add(range("strategy.exit.maxHoldingDays", 1, 60, "1"));
        r.add(range("strategy.allocation.amountPerStock", 1_000, TrialInput.MAX_PRINCIPAL, "1"));
        r.add(range("strategy.allocation.maxPositions", 1, 20, "1"));
        r.add(range("strategy.picksPerDirection", 1, 10, "1"));
        return r;
    }

    static List<Indicator> indicators() {
        List<Indicator> list = new ArrayList<>();
        for (ConditionKey key : ConditionKey.values()) {
            list.add(indicator(key));
        }
        return list;
    }

    /** 給 {@link TrialInput} 檢查條件數值的範圍，和 {@code GET /options} 的 indicators 用同一份。 */
    static Indicator indicator(ConditionKey key) {
        String g = key.group().name();
        return switch (key) {
            case CHIP_INSTITUTIONAL_NET -> new Indicator(key.name(), g, "三大法人買賣超", "股",
                    "外資、投信、自營商當天合計買進減賣出的股數，正數是買超", null, null, bd("1000"));
            case CHIP_FOREIGN_NET -> new Indicator(key.name(), g, "外資買賣超", "股", "外資當天買進減賣出的股數，正數是買超",
                    null, null, bd("1000"));
            case SCORE_TECHNICAL_SHORT -> score(key, "技術面評分（短期）",
                    "RSI、MACD、5 日均線的綜合分數，用標準權重，不隨你的權重改變");
            case SCORE_TECHNICAL_MID -> score(key, "技術面評分（中期）", "均線排列、收盤價和 20 日均線的位置、布林通道位置的綜合");
            case SCORE_TECHNICAL_LONG -> score(key, "技術面評分（長期）", "20 日均線和 60 個交易日前比的方向，加上股價在近期高低區間的位置（太高扣分、太低加分）");
            case SCORE_CHIP_SHORT -> score(key, "籌碼面評分（短期）", "當天三大法人合計是買超（1）或賣超（-1）");
            case SCORE_CHIP_MID -> score(key, "籌碼面評分（中期）", "最近 5 天三大法人買超、賣超方向的平均");
            case PRICE_LAST -> new Indicator(key.name(), g, "收盤價", "元", "當天收盤價（未還原）", bd("0"), null,
                    bd("0.01"));
            case PRICE_CHANGE_PCT -> new Indicator(key.name(), g, "今日漲跌幅", "%",
                    "收盤價和前一天收盤價比較；除權息當天用還原後的前一天收盤價，不會顯示成大跌", bd("-10"), bd("10"),
                    bd("0.1"));
            case PRICE_VS_MA5 -> new Indicator(key.name(), g, "收盤價 − 5 日均線", "元", "正數代表收盤價在 5 日均線之上",
                    null, null, bd("0.01"));
            case PRICE_VS_MA10 -> new Indicator(key.name(), g, "收盤價 − 10 日均線", "元",
                    "正數代表收盤價在 10 日均線之上", null, null, bd("0.01"));
            case PRICE_VS_MA20 -> new Indicator(key.name(), g, "收盤價 − 20 日均線", "元",
                    "正數代表收盤價在 20 日均線之上", null, null, bd("0.01"));
            case RSI14 -> new Indicator(key.name(), g, "RSI（14 日）", null, "0～100，一般 70 以上算過熱、30 以下算超賣",
                    bd("0"), bd("100"), bd("1"));
            case MACD_HIST -> new Indicator(key.name(), g, "MACD 柱狀圖", null, "正數代表短期動能比長期強", null, null,
                    bd("0.01"));
            case BOLL_UPPER_DIFF -> new Indicator(key.name(), g, "收盤價 − 布林上緣", "元",
                    "正數代表收盤價已突破布林通道上緣（20 日、2 倍標準差）", null, null, bd("0.01"));
            case BOLL_LOWER_DIFF -> new Indicator(key.name(), g, "收盤價 − 布林下緣", "元",
                    "負數代表收盤價已跌破布林通道下緣（20 日、2 倍標準差）", null, null, bd("0.01"));
            case VOLUME_RATIO -> new Indicator(key.name(), g, "量比", "倍", "當天成交量 ÷ 近 20 日平均成交量", bd("0"), null,
                    bd("0.1"));
        };
    }

    private static Indicator score(ConditionKey key, String label, String description) {
        return new Indicator(key.name(), key.group().name(), label, null, description + "；-1～1，正數偏多", bd("-1"),
                bd("1"), bd("0.05"));
    }

    private static Range range(String field, long min, long max, String step) {
        return new Range(field, BigDecimal.valueOf(min), BigDecimal.valueOf(max), bd(step));
    }

    private static Range range(String field, String min, String max, String step) {
        return new Range(field, bd(min), bd(max), bd(step));
    }

    private static BigDecimal bd(String text) {
        return new BigDecimal(text);
    }
}
