package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TrialOptionsTest {

    @Test
    void defaultsPassValidation() throws Exception {
        String json = new ObjectMapper().writeValueAsString(TrialOptions.options().defaults());
        TrialSpec spec = TrialInput.parseTrial(json);
        assertThat(spec.principal()).isEqualTo(TrialOptions.DEFAULT_PRINCIPAL);
        assertThat(spec.conditions()).isEmpty();
    }

    @Test
    void everyConditionIsListedOnceWithAGroup() {
        var indicators = TrialOptions.options().indicators();
        assertThat(indicators).extracting(TrialOptions.Indicator::key)
                .containsExactly(java.util.Arrays.stream(ConditionKey.values()).map(Enum::name).toArray(String[]::new));
        assertThat(indicators).allSatisfy(i -> {
            assertThat(i.label()).isNotBlank();
            assertThat(i.description()).isNotBlank();
            assertThat(i.group()).isIn("CHIP", "SCORE", "PRICE", "TECHNICAL");
            assertThat(i.step()).isPositive();
        });
    }

    @Test
    void rangeEdgesMatchValidation() throws Exception {
        ObjectMapper json = new ObjectMapper();
        for (TrialOptions.Range r : TrialOptions.options().ranges()) {
            if (r.field().equals("principal") || r.field().contains("amountPerStock")) {
                continue;
            }
            for (var value : new java.math.BigDecimal[] { r.min(), r.max() }) {
                @SuppressWarnings("unchecked")
                Map<String, Object> body = json.readValue(json.writeValueAsString(TrialOptions.options().defaults()),
                        Map.class);
                set(body, r.field(), value);
                TrialInput.parseTrial(json.writeValueAsString(body));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void set(Map<String, Object> body, String field, Object value) {
        String[] parts = field.split("\\.");
        Map<String, Object> node = body;
        int last = parts.length - 1;
        if (parts[last].equals("PCT") || parts[last].equals("ATR")) {
            node = (Map<String, Object>) ((Map<String, Object>) body.get("strategy")).get("exit");
            node.put(parts[2], Map.of("mode", parts[last], "value", value));
            return;
        }
        for (int i = 0; i < last; i++) {
            node = (Map<String, Object>) node.get(parts[i]);
        }
        node.put(parts[last], value);
    }
}
