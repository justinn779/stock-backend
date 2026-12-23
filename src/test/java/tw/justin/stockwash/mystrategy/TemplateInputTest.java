package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 範本匯入的檢查（BE12）：任一份不合格就整份拒絕，錯誤指出哪一個欄位。 */
class TemplateInputTest {

    private static String template(String id, String name, String tagline, String horizon, String validation,
            String strategy) {
        return "{\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"tagline\":\"" + tagline + "\",\"horizon\":\""
                + horizon + "\",\"strategy\":" + strategy + ",\"validation\":" + validation + "}";
    }

    private static final String VALIDATION = "{\"from\":\"2024-01-02\",\"to\":\"2025-12-04\",\"summary\":\"贏過大盤\"}";
    private static final String STRATEGY = MyStrategyOverviewApiTest.strategy("LONG", TrialInputTest.NO_CONDITIONS);

    private static String one(String template) {
        return "{\"templates\":[" + template + "]}";
    }

    private static String field(String body) {
        try {
            TemplateInput.parse(body);
        } catch (InvalidParameterException e) {
            return String.valueOf(e.field());
        }
        throw new AssertionError("應該是 400：" + body);
    }

    @Test
    void parsesAndKeepsTheOrder() {
        List<TemplateInput.Parsed> parsed = TemplateInput.parse("{\"templates\":["
                + template("b-2", "乙", "說明", "MID", VALIDATION, STRATEGY) + ","
                + template("a1", "甲", "說明", "SHORT", VALIDATION, STRATEGY) + "]}");
        assertThat(parsed).extracting(TemplateInput.Parsed::id).containsExactly("b-2", "a1");
        assertThat(parsed.get(0).strategyJson()).contains("\"direction\":\"LONG\"");
        assertThat(TemplateInput.parse("{\"templates\":[]}")).isEmpty();
    }

    @Test
    void rejectsBadFields() {
        assertThat(field(one(template("Bad_ID", "甲", "說明", "MID", VALIDATION, STRATEGY)))).isEqualTo("templates[0].id");
        assertThat(field(one(template("a", "一二三四五六七八九十一二三四五六七八九十一", "說明", "MID", VALIDATION, STRATEGY))))
                .isEqualTo("templates[0].name");
        assertThat(field(one(template("a", "甲", "說".repeat(61), "MID", VALIDATION, STRATEGY))))
                .isEqualTo("templates[0].tagline");
        assertThat(field(one(template("a", "甲", "說明", "LONG", VALIDATION, STRATEGY)))).isEqualTo("templates[0].horizon");
        assertThat(field(one(template("a", "甲", "說明", "MID",
                "{\"from\":\"2025-12-04\",\"to\":\"2024-01-02\",\"summary\":\"x\"}", STRATEGY))))
                .isEqualTo("templates[0].validation.from");
        assertThat(field(one(template("a", "甲", "說明", "MID", "{\"from\":\"2024/01/02\",\"to\":\"2025-12-04\",\"summary\":\"x\"}",
                STRATEGY)))).isEqualTo("templates[0].validation.from");
        assertThat(field(one(template("a", "甲", "說明", "MID", VALIDATION, STRATEGY).replace("}}", "},\"results\":[]}"))))
                .isEqualTo("templates[0].results");
        assertThat(field("{\"templates\":[" + template("a", "甲", "說明", "MID", VALIDATION, STRATEGY) + ","
                + template("a", "乙", "說明", "MID", VALIDATION, STRATEGY) + "]}")).isEqualTo("templates[1].id");
        assertThat(field(one(template("a", "甲", "說明", "MID", VALIDATION,
                MyStrategyOverviewApiTest.strategy("BOTH", TrialInputTest.NO_CONDITIONS)))))
                .isEqualTo("templates[0].strategy.direction");
        assertThat(field(one(template("a", "甲", "說明", "MID", VALIDATION,
                STRATEGY.replace("\"rsiWeight\":2", "\"rsiWeight\":9"))))).isEqualTo("templates[0].strategy.score.rsiWeight");
        assertThat(field("{\"templates\":{}}")).isEqualTo("templates");
        assertThat(field("{}")).isEqualTo("templates");
    }

    @Test
    void fixedAmountMustFitTheSmallestPrincipal() {
        String fixed = STRATEGY.replace(TrialInputTest.EQUAL,
                "{\"mode\":\"FIXED\",\"amountPerStock\":50000,\"maxPositions\":10}");
        assertThat(field(one(template("a", "甲", "說明", "MID", VALIDATION, fixed))))
                .isEqualTo("templates[0].strategy.allocation.amountPerStock");
    }
}
