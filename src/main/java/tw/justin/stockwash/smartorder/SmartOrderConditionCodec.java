package tw.justin.stockwash.smartorder;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/** SmartOrderRule 的條件欄位是 TEXT 存 JSON 字串，這裡統一做編解碼。 */
public final class SmartOrderConditionCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SmartOrderConditionCodec() {
    }

    public static String encode(List<SmartOrderCondition> conditions) {
        try {
            return MAPPER.writeValueAsString(conditions == null ? List.of() : conditions);
        } catch (Exception e) {
            throw new IllegalArgumentException("條件序列化失敗", e);
        }
    }

    public static List<SmartOrderCondition> decode(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<List<SmartOrderCondition>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }
}
