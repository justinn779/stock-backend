package tw.justin.stockwash.quote;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;

/** 讀取來源回應的共用方法。 */
final class Json {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private Json() {
    }

    static JsonNode parse(String body) {
        try {
            return MAPPER.readTree(body == null ? "" : body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("回應不是 JSON", e);
        }
    }

    /** 沒有值、空字串、「-」或不是數字都回傳 null。 */
    static BigDecimal decimal(JsonNode node) {
        String text = node.asText("").strip();
        if (text.isEmpty() || text.equals("-")) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
