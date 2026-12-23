package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 400 訊息用的中文名稱與單位。訊息會直接顯示給使用者，所以不能出現 {@code strategy.exit.maxHoldingDays} 這類欄位代號；
 * 欄位代號只放在回應的 {@code field}。
 */
final class FieldLabels {

    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("principal", "投入金額"),
            Map.entry("strategy", "策略設定"),
            Map.entry("score", "評分設定"),
            Map.entry("score.rsiWeight", "RSI 的比重"),
            Map.entry("score.macdWeight", "MACD 的比重"),
            Map.entry("score.ma5Weight", "均線的比重"),
            Map.entry("score.technicalWeight", "技術面比重"),
            Map.entry("score.entryThreshold", "入選最低分數"),
            Map.entry("direction", "方向"),
            Map.entry("conditions", "進場條件"),
            Map.entry("conditions.logic", "條件的合併方式"),
            Map.entry("conditions.items", "條件清單"),
            Map.entry("indicatorKey", "指標"),
            Map.entry("operator", "比較方式"),
            Map.entry("value", "數值"),
            Map.entry("exit", "賣出設定"),
            Map.entry("exit.takeProfit", "停利"),
            Map.entry("exit.takeProfit.mode", "停利的方式"),
            Map.entry("exit.takeProfit.value", "停利幅度"),
            Map.entry("exit.stopLoss", "停損"),
            Map.entry("exit.stopLoss.mode", "停損的方式"),
            Map.entry("exit.stopLoss.value", "停損幅度"),
            Map.entry("exit.maxHoldingDays", "最長持有天數"),
            Map.entry("exit.scoreWeakens", "評分轉弱就賣出"),
            Map.entry("exit.conditionsFail", "條件不再成立就賣出"),
            Map.entry("allocation", "資金分配"),
            Map.entry("allocation.mode", "分配方式"),
            Map.entry("allocation.amountPerStock", "每檔金額"),
            Map.entry("allocation.maxPositions", "同時最多持有檔數"),
            Map.entry("picksPerDirection", "每個方向每天最多選幾檔"),
            Map.entry("skipLimitLocked", "漲跌停鎖死視為買不到"),
            Map.entry("page", "頁碼"),
            Map.entry("size", "每頁筆數"));

    private static final Map<String, String> UNITS = Map.of("principal", "元", "allocation.amountPerStock", "元",
            "exit.maxHoldingDays", "個交易日", "allocation.maxPositions", "檔", "picksPerDirection", "檔", "size", "筆");

    private static final Map<String, String> OPTIONS = Map.ofEntries(Map.entry("LONG", "偏多"),
            Map.entry("SHORT", "偏空"), Map.entry("BOTH", "兩者都做"), Map.entry("AND", "全部符合"),
            Map.entry("OR", "任一符合"), Map.entry("PCT", "百分比"), Map.entry("ATR", "近期波動的倍數"),
            Map.entry("EQUAL", "平均分配"), Map.entry("SCORE_WEIGHTED", "依分數分配"), Map.entry("FIXED", "自己設定每檔金額"),
            Map.entry("GT", "大於"), Map.entry("GTE", "大於或等於"), Map.entry("LT", "小於"), Map.entry("LTE", "小於或等於"));

    private static final Pattern ITEM = Pattern.compile("conditions\\.items\\[(\\d+)]\\.?(.*)");

    private FieldLabels() {
    }

    private static String key(String field) {
        return field == null ? "" : field.startsWith("strategy.") ? field.substring("strategy.".length()) : field;
    }

    /** 「最長持有天數」、「第 2 個條件的數值」；不認得的欄位不顯示代號。 */
    static String name(String field) {
        String k = key(field);
        Matcher m = ITEM.matcher(k);
        if (m.matches()) {
            String prefix = "第 " + (Integer.parseInt(m.group(1)) + 1) + " 個條件";
            return m.group(2).isEmpty() ? prefix : prefix + "的" + NAMES.getOrDefault(m.group(2), "設定");
        }
        return NAMES.getOrDefault(k, "這個設定");
    }

    static String unit(String field) {
        return UNITS.getOrDefault(key(field), "");
    }

    static boolean isMoney(String field) {
        return "元".equals(unit(field));
    }

    static String option(String code) {
        return OPTIONS.getOrDefault(code, code);
    }

    /** 金額：整萬、整億用「萬」「億」，其他加千分位。 */
    static String money(BigDecimal value) {
        BigDecimal v = value.stripTrailingZeros();
        BigDecimal yi = BigDecimal.valueOf(100_000_000L);
        BigDecimal wan = BigDecimal.valueOf(10_000L);
        if (v.signum() > 0 && v.remainder(yi).signum() == 0) {
            return v.divide(yi).toPlainString() + " 億";
        }
        if (v.signum() > 0 && v.remainder(wan).signum() == 0) {
            return v.divide(wan).toPlainString() + " 萬";
        }
        return String.format("%,d", v.setScale(0, java.math.RoundingMode.DOWN).longValue());
    }

    /** 範圍或目前值的寫法：金額用萬／億或千分位並含「元」，其他直接寫數字。 */
    static String amount(String field, BigDecimal value) {
        if (!isMoney(field)) {
            return value.stripTrailingZeros().toPlainString();
        }
        String m = money(value);
        return m.endsWith("萬") || m.endsWith("億") ? m + "元" : m + " 元";
    }
}
