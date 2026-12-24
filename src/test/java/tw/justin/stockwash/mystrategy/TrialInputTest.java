package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tw.justin.stockwash.screener.Direction;

class TrialInputTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);

    static String body(String principal, String score, String direction, String conditions, String exit,
            String allocation, String tail) {
        return "{\"principal\":" + principal + ",\"strategy\":{\"score\":" + score + ",\"direction\":\"" + direction
                + "\",\"conditions\":" + conditions + ",\"exit\":" + exit + ",\"allocation\":" + allocation + tail
                + "}}";
    }

    static final String SCORE = "{\"rsiWeight\":2,\"macdWeight\":2,\"ma5Weight\":2,\"technicalWeight\":0.5,\"entryThreshold\":0.3}";
    static final String NO_CONDITIONS = "{\"logic\":\"AND\",\"items\":[]}";
    static final String EXIT = "{\"takeProfit\":{\"mode\":\"ATR\",\"value\":0.5},\"stopLoss\":{\"mode\":\"ATR\",\"value\":0.5},"
            + "\"maxHoldingDays\":1,\"scoreWeakens\":false,\"conditionsFail\":false}";
    static final String EQUAL = "{\"mode\":\"EQUAL\",\"amountPerStock\":null,\"maxPositions\":10}";
    static final String TAIL = ",\"picksPerDirection\":5,\"skipLimitLocked\":false";

    static String v1() {
        return body("100000000", SCORE, "BOTH", NO_CONDITIONS, EXIT, EQUAL, TAIL);
    }

    private static InvalidParameterException invalid(String json) {
        try {
            TrialInput.parseTrial(json);
        } catch (InvalidParameterException e) {
            return e;
        }
        throw new AssertionError("應該是 400：" + json);
    }

    @Test
    void parsesV1() {
        TrialSpec t = TrialInput.parseTrial(v1());
        assertThat(t.principal()).isEqualTo(100_000_000);
        assertThat(t.directions()).containsExactly(Direction.LONG, Direction.SHORT);
        assertThat(t.takeProfit().mode()).isEqualTo(TrialSpec.ExitMode.ATR);
        assertThat(t.score().entryThreshold()).isEqualByComparingTo("0.3");
        assertThat(t.skipLimitLocked()).isFalse();
    }

    @Test
    void unknownOrMissingFieldsAre400WithTheField() {
        assertThat(invalid(v1().replace("\"skipLimitLocked\":false", "\"skipLimitLocked\":false,\"x\":1")).field())
                .isEqualTo("strategy.x");
        assertThat(invalid(v1().replace(",\"picksPerDirection\":5", "")).field()).isEqualTo("strategy.picksPerDirection");
        assertThat(invalid("[]").field()).isNull();
        assertThat(invalid("{oops").field()).isNull();
        assertThat(invalid("{\"principal\":1,\"strategy\":{},\"" + "a".repeat(11_000) + "\":1}").getMessage())
                .contains("10 KB");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"principal\":100000000|\"principal\":9999|principal",
            "\"maxHoldingDays\":1|\"maxHoldingDays\":61|strategy.exit.maxHoldingDays",
            "\"maxHoldingDays\":1|\"maxHoldingDays\":1.5|strategy.exit.maxHoldingDays",
            "\"technicalWeight\":0.5|\"technicalWeight\":0.52|strategy.score.technicalWeight",
            "\"technicalWeight\":0.5|\"technicalWeight\":0.85|strategy.score.technicalWeight",
            "\"entryThreshold\":0.3|\"entryThreshold\":0|strategy.score.entryThreshold",
            "\"rsiWeight\":2,\"macdWeight\":2,\"ma5Weight\":2|\"rsiWeight\":0,\"macdWeight\":0,\"ma5Weight\":0|strategy.score.rsiWeight",
            "\"direction\":\"BOTH\"|\"direction\":\"UP\"|strategy.direction",
            "\"mode\":\"ATR\",\"value\":0.5},\"stopLoss\"|\"mode\":\"PCT\",\"value\":101},\"stopLoss\"|strategy.exit.takeProfit.value",
            "\"stopLoss\":{\"mode\":\"ATR\",\"value\":0.5}|\"stopLoss\":{\"mode\":\"PCT\",\"value\":51}|strategy.exit.stopLoss.value",
            "\"stopLoss\":{\"mode\":\"ATR\",\"value\":0.5}|\"stopLoss\":{\"mode\":\"ATR\",\"value\":11}|strategy.exit.stopLoss.value",
            "\"conditionsFail\":false|\"conditionsFail\":true|strategy.exit.conditionsFail",
            "\"amountPerStock\":null|\"amountPerStock\":5000|strategy.allocation.amountPerStock",
            "\"maxPositions\":10|\"maxPositions\":21|strategy.allocation.maxPositions",
            "\"picksPerDirection\":5|\"picksPerDirection\":0|strategy.picksPerDirection",
            "\"skipLimitLocked\":false|\"skipLimitLocked\":\"no\"|strategy.skipLimitLocked" })
    void outOfRangeExplainsWhichField(String from, String to, String field) {
        InvalidParameterException e = invalid(v1().replace(from, to));
        assertThat(e.field()).isEqualTo(field);
        assertNoFieldCode(e.getMessage());
    }

    /** 訊息會直接顯示給使用者：不能有欄位代號（小寫英文字），只允許 RSI、MACD、KB、JSON 這類大寫縮寫。 */
    static void assertNoFieldCode(String message) {
        assertThat(message).isNotBlank().doesNotContainPattern("[a-z]").doesNotContain("[").doesNotContain("_");
    }

    @Test
    void messagesUseChineseNamesAndUnits() {
        assertThat(invalid(v1().replace("\"maxHoldingDays\":1", "\"maxHoldingDays\":61")).getMessage())
                .isEqualTo("「最長持有天數」要在 1～60 個交易日之間，目前是 61 個交易日");
        assertThat(invalid(v1().replace("\"principal\":100000000", "\"principal\":9999")).getMessage())
                .isEqualTo("「投入金額」要在 1 萬元～1 億元之間，目前是 9,999 元");
        assertThat(invalid(v1().replace("\"direction\":\"BOTH\"", "\"direction\":\"UP\"")).getMessage())
                .isEqualTo("「方向」只能選兩者都做、偏多、偏空");
        String fixed = "{\"mode\":\"FIXED\",\"amountPerStock\":%s,\"maxPositions\":3}";
        assertThat(invalid(body("100000", SCORE, "LONG", NO_CONDITIONS, EXIT, fixed.formatted("999"), TAIL))
                .getMessage()).isEqualTo("「每檔金額」至少 1,000 元，目前是 999 元");
        assertThat(invalid(body("100000", SCORE, "LONG", NO_CONDITIONS, EXIT, fixed.formatted("100001"), TAIL))
                .getMessage()).isEqualTo("每檔金額不能超過投入金額 10 萬元");
        String badItem = "{\"logic\":\"AND\",\"items\":[{\"indicatorKey\":\"RSI14\",\"operator\":\"GT\",\"value\":\"x\"}]}";
        InvalidParameterException e = invalid(body("100000", SCORE, "LONG", badItem, EXIT, EQUAL, TAIL));
        assertThat(e.field()).isEqualTo("strategy.conditions.items[0].value");
        assertThat(e.getMessage()).isEqualTo("「第 1 個條件的數值」必須是數字");
    }

    @Test
    void structuralErrorsHaveNoFieldCodes() {
        for (String json : new String[] { v1().replace(",\"picksPerDirection\":5", ""),
                v1().replace("\"skipLimitLocked\":false", "\"skipLimitLocked\":false,\"x\":1"),
                v1().replace("\"score\":{", "\"score\":1,\"y\":{"), "[]", "{oops", "",
                v1().replace("\"items\":[]", "\"items\":{}"),
                v1().replace("\"amountPerStock\":null", "\"amountPerStock\":5000"),
                v1().replace("\"logic\":\"AND\"", "\"logic\":1"),
                v1().replace("\"maxPositions\":10", "\"maxPositions\":\"ten\"") }) {
            assertNoFieldCode(invalid(json).getMessage());
        }
    }

    @Test
    void fixedAllocationRules() {
        String fixed = "{\"mode\":\"FIXED\",\"amountPerStock\":%s,\"maxPositions\":3}";
        assertThat(TrialInput.parseTrial(body("100000", SCORE, "LONG", NO_CONDITIONS, EXIT, fixed.formatted("20000"),
                TAIL)).amountPerStock()).isEqualTo(20_000L);
        assertThat(invalid(body("100000", SCORE, "LONG", NO_CONDITIONS, EXIT, fixed.formatted("null"), TAIL)).field())
                .isEqualTo("strategy.allocation.amountPerStock");
        assertThat(invalid(body("100000", SCORE, "LONG", NO_CONDITIONS, EXIT, fixed.formatted("999"), TAIL)).field())
                .isEqualTo("strategy.allocation.amountPerStock");
        assertThat(invalid(body("100000", SCORE, "LONG", NO_CONDITIONS, EXIT, fixed.formatted("100001"), TAIL))
                .getMessage()).contains("不能超過投入金額");
    }

    private static String condition(String key, String value) {
        return "{\"logic\":\"AND\",\"items\":[{\"indicatorKey\":\"" + key + "\",\"operator\":\"GT\",\"value\":"
                + value + "}]}";
    }

    /** 條件數值的範圍和 GET /options 的 indicators 一致：上下限本身可以，超出一個間隔就 400。 */
    @Test
    void conditionValuesFollowOptionRanges() {
        int checked = 0;
        for (TrialOptions.Indicator ind : TrialOptions.indicators()) {
            String ip = "strategy.conditions.items[0].value";
            if (ind.min() != null) {
                TrialInput.parseTrial(body("100000", SCORE, "LONG", condition(ind.key(), ind.min().toPlainString()), EXIT,
                        EQUAL, TAIL));
                InvalidParameterException e = invalid(body("100000", SCORE, "LONG",
                        condition(ind.key(), ind.min().subtract(ind.step()).toPlainString()), EXIT, EQUAL, TAIL));
                assertThat(e.field()).as(ind.key()).isEqualTo(ip);
                assertNoFieldCode(e.getMessage());
                checked++;
            }
            if (ind.max() != null) {
                TrialInput.parseTrial(body("100000", SCORE, "LONG", condition(ind.key(), ind.max().toPlainString()), EXIT,
                        EQUAL, TAIL));
                InvalidParameterException e = invalid(body("100000", SCORE, "LONG",
                        condition(ind.key(), ind.max().add(ind.step()).toPlainString()), EXIT, EQUAL, TAIL));
                assertThat(e.field()).as(ind.key()).isEqualTo(ip);
                checked++;
            }
            if (ind.min() == null && ind.max() == null) {
                TrialInput.parseTrial(body("100000", SCORE, "LONG", condition(ind.key(), "-99999999"), EXIT, EQUAL, TAIL));
            }
        }
        assertThat(checked).isGreaterThan(10);
        InvalidParameterException rsi = invalid(body("100000", SCORE, "LONG", condition("RSI14", "1000"), EXIT, EQUAL,
                TAIL));
        assertThat(rsi.getMessage()).isEqualTo("第 1 個條件「RSI（14 日）」的數值要在 0～100 之間，目前是 1000");
        assertThat(invalid(body("100000", SCORE, "LONG", condition("VOLUME_RATIO", "-1"), EXIT, EQUAL, TAIL))
                .getMessage()).isEqualTo("第 1 個條件「量比」的數值至少 0 倍，目前是 -1");
    }

    @Test
    void conditionsAreChecked() {
        String six = "{\"logic\":\"AND\",\"items\":[" + "{\"indicatorKey\":\"RSI14\",\"operator\":\"LT\",\"value\":30},"
                .repeat(6).replaceAll(",$", "") + "]}";
        assertThat(invalid(body("100000", SCORE, "LONG", six, EXIT, EQUAL, TAIL)).field())
                .isEqualTo("strategy.conditions.items");
        String margin = "{\"logic\":\"AND\",\"items\":[{\"indicatorKey\":\"CHIP_MARGIN_BALANCE\",\"operator\":\"GT\",\"value\":0}]}";
        assertThat(invalid(body("100000", SCORE, "LONG", margin, EXIT, EQUAL, TAIL)).field())
                .isEqualTo("strategy.conditions.items[0].indicatorKey");
        String eq = "{\"logic\":\"AND\",\"items\":[{\"indicatorKey\":\"RSI14\",\"operator\":\"EQ\",\"value\":30}]}";
        assertThat(invalid(body("100000", SCORE, "LONG", eq, EXIT, EQUAL, TAIL)).field())
                .isEqualTo("strategy.conditions.items[0].operator");
    }

    @Test
    void sameMeaningGivesSameId() {
        String a = body("100000", SCORE, "LONG",
                "{\"logic\":\"AND\",\"items\":[{\"indicatorKey\":\"RSI14\",\"operator\":\"LT\",\"value\":30},"
                        + "{\"indicatorKey\":\"CHIP_FOREIGN_NET\",\"operator\":\"GT\",\"value\":0}]}",
                EXIT, EQUAL, TAIL);
        String b = body("100000.0", SCORE.replace("0.5,", "0.50,").replace("0.3}", "0.30}"), "LONG",
                "{\"items\":[{\"value\":0.0,\"operator\":\"GT\",\"indicatorKey\":\"CHIP_FOREIGN_NET\"},"
                        + "{\"indicatorKey\":\"RSI14\",\"operator\":\"LT\",\"value\":30.00}],\"logic\":\"AND\"}",
                EXIT.replace("0.5}", "0.500}"), EQUAL, TAIL);
        assertThat(TrialInput.trialId(TrialInput.parseTrial(a), DAY))
                .isEqualTo(TrialInput.trialId(TrialInput.parseTrial(b), DAY));
        String noConditionsOr = body("100000", SCORE, "LONG", "{\"logic\":\"OR\",\"items\":[]}", EXIT, EQUAL, TAIL);
        String noConditionsAnd = body("100000", SCORE, "LONG", NO_CONDITIONS, EXIT, EQUAL, TAIL);
        assertThat(TrialInput.trialId(TrialInput.parseTrial(noConditionsOr), DAY))
                .isEqualTo(TrialInput.trialId(TrialInput.parseTrial(noConditionsAnd), DAY));
        assertThat(TrialInput.trialId(TrialInput.parseTrial(noConditionsAnd), DAY)).isNotEqualTo(
                TrialInput.trialId(TrialInput.parseTrial(noConditionsAnd), DAY.plusDays(1)));
        assertThat(TrialInput.trialId(TrialInput.parseTrial(noConditionsAnd), DAY)).isNotEqualTo(
                TrialInput.trialId(TrialInput.parseTrial(noConditionsAnd.replace("100000,", "100001,")), DAY));
    }

    @Test
    void notAllFieldsMissing() {
        assertThatThrownBy(() -> TrialInput.parseTrial("{\"principal\":100000}"))
                .isInstanceOf(InvalidParameterException.class);
    }
}
