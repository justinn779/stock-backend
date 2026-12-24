package tw.justin.stockwash.mystrategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;

/**
 * 檢查並正規化試算的輸入（BE5，api.md 的 {@code StrategyInput}）。全部欄位必填，沒有值用 null；不認得的欄位回 400。
 * 錯誤訊息說明怎麼改，可以直接顯示。
 */
public final class TrialInput {

    /** 要求內容上限。 */
    public static final int MAX_BODY_BYTES = 10 * 1024;
    public static final long MIN_PRINCIPAL = 10_000;
    public static final long MAX_PRINCIPAL = 100_000_000;
    public static final int MAX_CONDITIONS = 5;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final BigDecimal STEP = new BigDecimal("0.05");

    private TrialInput() {
    }

    /** {@code { principal, strategy }} */
    public static TrialSpec parseTrial(String body) {
        JsonNode root = read(body);
        fields(root, "", Set.of("principal", "strategy"));
        long principal = integer(root, "principal", MIN_PRINCIPAL, MAX_PRINCIPAL, "");
        return parseStrategy(root.get("strategy"), "strategy.", principal);
    }

    /** 使用者送來的策略內容，原樣放回試算結果。先呼叫 {@link #parseTrial} 檢查過。 */
    public static Object rawStrategy(String body) {
        return JSON.convertValue(read(body).get("strategy"), java.util.LinkedHashMap.class);
    }

    static JsonNode read(String body) {
        if (body == null || body.isBlank()) {
            throw new InvalidParameterException(null, "缺少要求內容");
        }
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            throw new InvalidParameterException(null, "要求內容超過 10 KB");
        }
        try {
            JsonNode node = JSON.readTree(body);
            if (node == null || !node.isObject()) {
                throw new InvalidParameterException(null, "要求內容必須是 JSON 物件");
            }
            return node;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new InvalidParameterException(null, "要求內容不是正確的 JSON");
        }
    }

    /** @param principal 投入金額；只算今天的選股時傳 0，FIXED 的金額就不檢查上限 */
    public static TrialSpec parseStrategy(JsonNode s, String p, long principal) {
        object(s, p.isEmpty() ? null : p.substring(0, p.length() - 1));
        fields(s, p, Set.of("score", "direction", "conditions", "exit", "allocation", "picksPerDirection",
                "skipLimitLocked"));

        JsonNode score = object(s.get("score"), p + "score");
        fields(score, p + "score.", Set.of("rsiWeight", "macdWeight", "ma5Weight", "technicalWeight", "entryThreshold"));
        int rsi = (int) integer(score, "rsiWeight", 0, 4, p + "score.");
        int macd = (int) integer(score, "macdWeight", 0, 4, p + "score.");
        int ma5 = (int) integer(score, "ma5Weight", 0, 4, p + "score.");
        if (rsi + macd + ma5 == 0) {
            throw new InvalidParameterException(p + "score.rsiWeight", "RSI、MACD、均線的比重不能全部是 0，至少要有一項大於 0");
        }
        BigDecimal technical = stepped(score, "technicalWeight", BigDecimal.ZERO, new BigDecimal("0.80"), p + "score.",
                "技術面比重");
        BigDecimal threshold = stepped(score, "entryThreshold", STEP, new BigDecimal("0.75"), p + "score.",
                "入選最低分數");

        String direction = option(s, "direction", Set.of("LONG", "SHORT", "BOTH"), p);
        List<Direction> directions = switch (direction) {
            case "LONG" -> List.of(Direction.LONG);
            case "SHORT" -> List.of(Direction.SHORT);
            default -> List.of(Direction.LONG, Direction.SHORT);
        };

        JsonNode conditions = object(s.get("conditions"), p + "conditions");
        fields(conditions, p + "conditions.", Set.of("logic", "items"));
        TrialSpec.Logic logic = TrialSpec.Logic.valueOf(option(conditions, "logic", Set.of("AND", "OR"),
                p + "conditions."));
        JsonNode items = conditions.get("items");
        if (items == null || !items.isArray()) {
            throw new InvalidParameterException(p + "conditions.items", "條件清單的格式不正確，請更新網頁後再試");
        }
        if (items.size() > MAX_CONDITIONS) {
            throw new InvalidParameterException(p + "conditions.items", "條件最多 5 個，請刪掉 " + (items.size() - 5) + " 個");
        }
        List<TrialSpec.Condition> list = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            String ip = p + "conditions.items[" + i + "].";
            JsonNode item = object(items.get(i), ip.substring(0, ip.length() - 1));
            fields(item, ip, Set.of("indicatorKey", "operator", "value"));
            ConditionKey key;
            try {
                key = ConditionKey.valueOf(text(item, "indicatorKey", ip));
            } catch (IllegalArgumentException e) {
                throw new InvalidParameterException(ip + "indicatorKey", "這個條件不能用在試算，請從條件清單選擇");
            }
            TrialSpec.Operator op = TrialSpec.Operator.valueOf(option(item, "operator",
                    Set.of("GT", "GTE", "LT", "LTE"), ip));
            list.add(new TrialSpec.Condition(key, op, conditionValue(item, key, ip)));
        }

        JsonNode exit = object(s.get("exit"), p + "exit");
        fields(exit, p + "exit.", Set.of("takeProfit", "stopLoss", "maxHoldingDays", "scoreWeakens", "conditionsFail"));
        TrialSpec.ExitRule takeProfit = exitRule(exit, "takeProfit", new BigDecimal("100"), p + "exit.", "停利");
        TrialSpec.ExitRule stopLoss = exitRule(exit, "stopLoss", new BigDecimal("50"), p + "exit.", "停損");
        int maxHolding = (int) integer(exit, "maxHoldingDays", 1, 60, p + "exit.");
        boolean scoreWeakens = bool(exit, "scoreWeakens", p + "exit.");
        boolean conditionsFail = bool(exit, "conditionsFail", p + "exit.");
        if (conditionsFail && list.isEmpty()) {
            throw new InvalidParameterException(p + "exit.conditionsFail", "沒有設定進場條件時，不能打開「條件不再成立就賣出」");
        }

        JsonNode allocation = object(s.get("allocation"), p + "allocation");
        fields(allocation, p + "allocation.", Set.of("mode", "amountPerStock", "maxPositions"));
        TrialSpec.Allocation mode = TrialSpec.Allocation.valueOf(option(allocation, "mode",
                Set.of("EQUAL", "SCORE_WEIGHTED", "FIXED"), p + "allocation."));
        JsonNode amountNode = required(allocation, "amountPerStock", p + "allocation.");
        Long amount = null;
        if (mode == TrialSpec.Allocation.FIXED) {
            if (amountNode.isNull()) {
                throw new InvalidParameterException(p + "allocation.amountPerStock", "自己設定每檔金額時，請填每檔要投入多少元（1,000 以上）");
            }
            amount = integer(allocation, "amountPerStock", 1_000, Long.MAX_VALUE, p + "allocation.");
            if (principal > 0 && amount > principal) {
                throw new InvalidParameterException(p + "allocation.amountPerStock", "每檔金額不能超過投入金額 "
                        + FieldLabels.amount("principal", BigDecimal.valueOf(principal)));
            }
        } else if (!amountNode.isNull()) {
            throw new InvalidParameterException(p + "allocation.amountPerStock", "只有「自己設定每檔金額」需要填每檔金額，其他分配方式請清空");
        }
        int maxPositions = (int) integer(allocation, "maxPositions", 1, 20, p + "allocation.");
        int picks = (int) integer(s, "picksPerDirection", 1, 10, p);
        boolean skipLocked = bool(s, "skipLimitLocked", p);
        return new TrialSpec(principal, new StrategyParams(rsi, macd, ma5, technical, threshold), directions, logic, list,
                takeProfit, stopLoss, maxHolding, scoreWeakens, conditionsFail, mode, amount, maxPositions, picks,
                skipLocked);
    }

    // ---------------------------------------------------------------- 正規化 ----

    /**
     * 意思相同的寫法得到相同的字串：數字去掉多餘的 0、沒有條件時不看 AND/OR、條件依內容排序（AND、OR 都和順序無關）。
     * 投入金額和資料日也包含在內。
     */
    public static String canonical(TrialSpec t, LocalDate dataDate) {
        List<String> conditions = new ArrayList<>();
        for (TrialSpec.Condition c : t.conditions()) {
            conditions.add(c.key() + " " + c.operator() + " " + plain(c.value()));
        }
        conditions.sort(null);
        return String.join("|", "v1", String.valueOf(t.principal()), String.valueOf(dataDate),
                t.score().rsiWeight() + "," + t.score().macdWeight() + "," + t.score().ma5Weight(),
                plain(t.score().technicalWeight()), plain(t.score().entryThreshold()), t.directions().toString(),
                conditions.isEmpty() ? "-" : t.logic().name(), String.join(";", conditions), rule(t.takeProfit()),
                rule(t.stopLoss()), String.valueOf(t.maxHoldingDays()), String.valueOf(t.scoreWeakens()),
                String.valueOf(t.conditionsFail()), t.allocation().name(), String.valueOf(t.amountPerStock()),
                String.valueOf(t.maxPositions()), String.valueOf(t.picksPerDirection()),
                String.valueOf(t.skipLimitLocked()));
    }

    /** 試算編號：正規化後的參數＋投入金額＋資料日的雜湊。 */
    public static String trialId(TrialSpec t, LocalDate dataDate) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical(t, dataDate)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String rule(TrialSpec.ExitRule r) {
        return r == null ? "off" : r.mode() + ":" + plain(r.value());
    }

    private static String plain(BigDecimal value) {
        return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
    }

    // ---------------------------------------------------------------- 欄位 ----

    private static JsonNode object(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            throw new InvalidParameterException(field, (field == null ? "要求內容" : "「" + FieldLabels.name(field) + "」")
                    + "的格式不正確，請更新網頁後再試");
        }
        return node;
    }

    private static void fields(JsonNode node, String p, Set<String> allowed) {
        for (Iterator<String> it = node.fieldNames(); it.hasNext();) {
            String name = it.next();
            if (!allowed.contains(name)) {
                throw new InvalidParameterException(p + name, "有不認得的設定，請更新網頁後再試");
            }
        }
        for (String name : allowed) {
            if (!node.has(name)) {
                throw new InvalidParameterException(p + name, "缺少「" + FieldLabels.name(p + name) + "」，請更新網頁後再試");
            }
        }
    }

    private static JsonNode required(JsonNode node, String name, String p) {
        JsonNode v = node.get(name);
        if (v == null) {
            throw new InvalidParameterException(p + name, "缺少「" + FieldLabels.name(p + name) + "」，請更新網頁後再試");
        }
        return v;
    }

    private static long integer(JsonNode node, String name, long min, long max, String p) {
        JsonNode v = required(node, name, p);
        if (!v.isIntegralNumber() && !(v.isNumber() && v.decimalValue().stripTrailingZeros().scale() <= 0)) {
            throw new InvalidParameterException(p + name, "「" + FieldLabels.name(p + name) + "」必須是整數");
        }
        BigDecimal d = v.decimalValue();
        if (d.compareTo(BigDecimal.valueOf(min)) < 0 || d.compareTo(BigDecimal.valueOf(max)) > 0) {
            String f = p + name;
            String unit = FieldLabels.isMoney(f) ? "" : FieldLabels.unit(f);
            String lo = FieldLabels.amount(f, BigDecimal.valueOf(min));
            String range = max == Long.MAX_VALUE ? "至少 " + lo + (unit.isEmpty() ? "" : " " + unit)
                    : "要在 " + lo + "～" + FieldLabels.amount(f, BigDecimal.valueOf(max))
                            + (FieldLabels.isMoney(f) ? "之間" : unit.isEmpty() ? " 之間" : " " + unit + "之間");
            throw new InvalidParameterException(f, "「" + FieldLabels.name(f) + "」" + range + "，目前是 "
                    + FieldLabels.amount(f, d) + (unit.isEmpty() ? "" : " " + unit));
        }
        return d.longValueExact();
    }

    private static BigDecimal number(JsonNode node, String name, String p) {
        JsonNode v = required(node, name, p);
        if (!v.isNumber()) {
            throw new InvalidParameterException(p + name, "「" + FieldLabels.name(p + name) + "」必須是數字");
        }
        return v.decimalValue();
    }

    /** 條件數值：範圍和 {@code GET /options} 的 indicators 一致；沒有上下限的指標不檢查。 */
    private static BigDecimal conditionValue(JsonNode item, ConditionKey key, String ip) {
        BigDecimal v = number(item, "value", ip);
        TrialOptions.Indicator indicator = TrialOptions.indicator(key);
        BigDecimal min = indicator.min();
        BigDecimal max = indicator.max();
        if ((min != null && v.compareTo(min) < 0) || (max != null && v.compareTo(max) > 0)) {
            String unit = indicator.unit() == null ? "" : " " + indicator.unit();
            String range = min != null && max != null ? "要在 " + plain(min) + "～" + plain(max) + unit + " 之間"
                    : min != null ? "至少 " + plain(min) + unit : "最多 " + plain(max) + unit;
            String prefix = FieldLabels.name(ip + "value");
            String which = prefix.endsWith("的數值") ? prefix.substring(0, prefix.length() - 3) : prefix;
            throw new InvalidParameterException(ip + "value", which + "「" + indicator.label() + "」的數值" + range
                    + "，目前是 " + v.toPlainString());
        }
        return v;
    }

    /** min～max，間隔 0.05。 */
    private static BigDecimal stepped(JsonNode node, String name, BigDecimal min, BigDecimal max, String p, String label) {
        BigDecimal v = number(node, name, p);
        if (v.compareTo(min) < 0 || v.compareTo(max) > 0 || v.remainder(STEP).signum() != 0) {
            throw new InvalidParameterException(p + name, label + "要在 " + plain(min) + "～" + plain(max)
                    + " 之間，間隔 0.05，目前是 " + v.toPlainString());
        }
        return v.stripTrailingZeros();
    }

    private static String text(JsonNode node, String name, String p) {
        JsonNode v = required(node, name, p);
        if (!v.isTextual()) {
            throw new InvalidParameterException(p + name, "「" + FieldLabels.name(p + name) + "」的格式不正確，請重新選擇");
        }
        return v.asText();
    }

    private static String option(JsonNode node, String name, Set<String> options, String p) {
        String v = text(node, name, p);
        if (!options.contains(v)) {
            throw new InvalidParameterException(p + name, "「" + FieldLabels.name(p + name) + "」只能選"
                    + String.join("、", options.stream().sorted().map(FieldLabels::option).toList()));
        }
        return v;
    }

    private static boolean bool(JsonNode node, String name, String p) {
        JsonNode v = required(node, name, p);
        if (!v.isBoolean()) {
            throw new InvalidParameterException(p + name, "「" + FieldLabels.name(p + name) + "」只能選開或關");
        }
        return v.booleanValue();
    }

    /** null 是關閉；PCT 的上限依停利或停損不同，ATR 是 0.1～10 倍。 */
    private static TrialSpec.ExitRule exitRule(JsonNode exit, String name, BigDecimal pctMax, String p, String label) {
        JsonNode v = required(exit, name, p);
        if (v.isNull()) {
            return null;
        }
        String rp = p + name + ".";
        object(v, p + name);
        fields(v, rp, Set.of("mode", "value"));
        TrialSpec.ExitMode mode = TrialSpec.ExitMode.valueOf(option(v, "mode", Set.of("PCT", "ATR"), rp));
        BigDecimal value = number(v, "value", rp);
        BigDecimal min = mode == TrialSpec.ExitMode.PCT ? new BigDecimal("0.5") : new BigDecimal("0.1");
        BigDecimal max = mode == TrialSpec.ExitMode.PCT ? pctMax : BigDecimal.TEN;
        if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new InvalidParameterException(rp + "value", label + (mode == TrialSpec.ExitMode.PCT
                    ? "幅度要在 " + plain(min) + "%～" + plain(max) + "% 之間"
                    : "要在近期波動的 " + plain(min) + "～" + plain(max) + " 倍之間") + "，目前是 " + value.toPlainString());
        }
        return new TrialSpec.ExitRule(mode, value.stripTrailingZeros());
    }
}
