package tw.justin.stockwash.mystrategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 檢查匯入的範本（back.md BE12，api.md 的 {@code TemplateInput}）。任一份不合格就整份拒絕，訊息說明怎麼改。
 * 最多 {@value #MAX_TEMPLATES} 份，可以是 0 份；方向必須是 {@code LONG}。
 */
public final class TemplateInput {

    public static final int MAX_TEMPLATES = 5;
    /** 範本要在這幾種金額試算；FIXED 的每檔金額不能超過最小的那一個。 */
    public static final List<Long> PRINCIPALS = List.of(30_000L, 100_000L, 300_000L, 1_000_000L);
    static final int MAX_BODY_BYTES = 64 * 1024;
    static final int MAX_NAME = 20;
    static final int MAX_TAGLINE = 60;
    static final int MAX_SUMMARY = 300;
    private static final Pattern ID = Pattern.compile("[a-z0-9-]{1,40}");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 一份已檢查過的範本；strategy、validation 存原本的 JSON 文字。 */
    public record Parsed(String id, String name, String tagline, String horizon, String strategyJson,
            String validationJson) {
    }

    private TemplateInput() {
    }

    /** {@code { templates: TemplateInput[] }} */
    public static List<Parsed> parse(String body) {
        if (body == null || body.isBlank()) {
            throw new InvalidParameterException(null, "缺少要求內容");
        }
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) {
            throw new InvalidParameterException(null, "要求內容超過 64 KB");
        }
        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new InvalidParameterException(null, "要求內容不是正確的 JSON");
        }
        if (root == null || !root.isObject()) {
            throw new InvalidParameterException(null, "要求內容必須是 JSON 物件");
        }
        fields(root, "", Set.of("templates"));
        JsonNode list = root.get("templates");
        if (!list.isArray()) {
            throw new InvalidParameterException("templates", "templates 必須是清單，沒有範本時用空清單 []");
        }
        if (list.size() > MAX_TEMPLATES) {
            throw new InvalidParameterException("templates", "範本最多 " + MAX_TEMPLATES + " 份，目前是 " + list.size() + " 份");
        }
        List<Parsed> parsed = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            String p = "templates[" + i + "].";
            JsonNode t = list.get(i);
            if (t == null || !t.isObject()) {
                throw new InvalidParameterException(p.substring(0, p.length() - 1), "每份範本必須是物件");
            }
            fields(t, p, Set.of("id", "name", "tagline", "horizon", "strategy", "validation"));
            String id = text(t, "id", p);
            if (!ID.matcher(id).matches()) {
                throw new InvalidParameterException(p + "id", "範本代號只能用小寫英文、數字與 -，最多 40 字");
            }
            if (!ids.add(id)) {
                throw new InvalidParameterException(p + "id", "範本代號 " + id + " 重複了");
            }
            String name = limited(t, "name", MAX_NAME, p, "名稱");
            String tagline = limited(t, "tagline", MAX_TAGLINE, p, "一句話說明");
            String horizon = text(t, "horizon", p);
            if (!horizon.equals("SHORT") && !horizon.equals("MID")) {
                throw new InvalidParameterException(p + "horizon", p + "horizon 只能是 MID、SHORT");
            }
            JsonNode strategy = t.get("strategy");
            TrialInput.parseStrategy(strategy, p + "strategy.", PRINCIPALS.get(0));
            if (!"LONG".equals(strategy.path("direction").asText())) {
                throw new InvalidParameterException(p + "strategy.direction", "範本只能做偏多，方向請用 LONG");
            }
            parsed.add(new Parsed(id, name, tagline, horizon, strategy.toString(),
                    validation(t.get("validation"), p + "validation.").toString()));
        }
        return parsed;
    }

    private static JsonNode validation(JsonNode v, String p) {
        if (v == null || !v.isObject()) {
            throw new InvalidParameterException(p.substring(0, p.length() - 1), "validation 必須是物件");
        }
        fields(v, p, Set.of("from", "to", "summary"));
        LocalDate from = date(v, "from", p);
        LocalDate to = date(v, "to", p);
        if (from.isAfter(to)) {
            throw new InvalidParameterException(p + "from", "驗證期間的開始日不能晚於結束日");
        }
        limited(v, "summary", MAX_SUMMARY, p, "驗證結果說明");
        return v;
    }

    private static void fields(JsonNode node, String p, Set<String> allowed) {
        for (Iterator<String> it = node.fieldNames(); it.hasNext();) {
            String name = it.next();
            if (!allowed.contains(name)) {
                throw new InvalidParameterException(p + name, "不認得的欄位 " + p + name + "，請刪除");
            }
        }
        for (String name : allowed) {
            if (!node.has(name)) {
                throw new InvalidParameterException(p + name, "缺少欄位 " + p + name);
            }
        }
    }

    private static String text(JsonNode node, String name, String p) {
        JsonNode v = node.get(name);
        if (v == null || !v.isTextual() || v.asText().isBlank()) {
            throw new InvalidParameterException(p + name, p + name + " 必須是不空白的文字");
        }
        return v.asText().strip();
    }

    private static String limited(JsonNode node, String name, int max, String p, String label) {
        String v = text(node, name, p);
        int length = v.codePointCount(0, v.length());
        if (length > max) {
            throw new InvalidParameterException(p + name, label + "最多 " + max + " 字，目前是 " + length + " 字");
        }
        return v;
    }

    private static LocalDate date(JsonNode node, String name, String p) {
        String v = text(node, name, p);
        try {
            return LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            throw new InvalidParameterException(p + name, p + name + " 必須是 YYYY-MM-DD 格式的日期");
        }
    }
}
