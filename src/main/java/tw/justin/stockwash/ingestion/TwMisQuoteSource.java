package tw.justin.stockwash.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.TwMisProperties;

/**
 * 透過證交所網站自用、非正式開放的 MIS 端點抓取台股近即時報價。
 * 這個端點沒有官方文件、有速率限制（約 3 次/5 秒），隨時可能被改版或限流。
 */
@Component
public class TwMisQuoteSource implements QuoteSource {

    private static final Logger log = LoggerFactory.getLogger(TwMisQuoteSource.class);

    private final TwMisProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public TwMisQuoteSource(TwMisProperties properties) {
        this.properties = properties;
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(8))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(15));
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    @Override
    public String sourceName() {
        return "TWSE_MIS";
    }

    @Override
    public List<RawQuoteDto> fetch(List<String> symbols) {
        if (symbols.isEmpty()) {
            return List.of();
        }

        // 這裡假設都是上市股票（tse_），上櫃股票要用 otc_ 前綴，之後若要追蹤上櫃標的需要擴充。
        String exChParam = symbols.stream()
                .map(symbol -> "tse_" + symbol + ".tw")
                .reduce((a, b) -> a + "|" + b)
                .orElse("");
        String body = restClient.get()
                .uri(properties.getBaseUrl() + "?ex_ch={exCh}&json=1&delay=0&_={ts}",
                        exChParam, System.currentTimeMillis())
                .retrieve()
                .body(String.class);

        List<RawQuoteDto> result = new ArrayList<>();
        JsonNode root = parseJson(body);
        if (root == null || !root.has("msgArray")) {
            log.warn("TWSE MIS 回應沒有 msgArray，可能被限流或 session 失效：{}", root);
            return result;
        }
        for (JsonNode item : root.get("msgArray")) {
            RawQuoteDto dto = toDto(item);
            if (dto != null) {
                result.add(dto);
            }
        }
        return result;
    }

    private JsonNode parseJson(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            log.warn("解析 TWSE MIS 回應失敗：{}", e.getMessage());
            return null;
        }
    }

    private RawQuoteDto toDto(JsonNode item) {
        String code = textOrNull(item, "c");
        if (code == null) {
            return null;
        }
        BigDecimal price = decimalOrNull(item, "z");
        if (price == null) {
            // 當天還沒成交時 z 會是 "-"，先退回昨收價當參考值
            price = decimalOrNull(item, "y");
        }
        BigDecimal bid = firstLevel(item, "b");
        BigDecimal ask = firstLevel(item, "a");
        Long volume = longOrNull(item, "v");
        Instant sourceTs = item.hasNonNull("tlong")
                ? Instant.ofEpochMilli(item.get("tlong").asLong())
                : Instant.now();

        return new RawQuoteDto(code, "TW", sourceName(), price, bid, ask, volume, sourceTs);
    }

    private BigDecimal firstLevel(JsonNode item, String field) {
        String raw = textOrNull(item, field);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String first = raw.split("_")[0];
        return parseDecimal(first);
    }

    private String textOrNull(JsonNode item, String field) {
        return item.hasNonNull(field) ? item.get(field).asText() : null;
    }

    private BigDecimal decimalOrNull(JsonNode item, String field) {
        return parseDecimal(textOrNull(item, field));
    }

    private Long longOrNull(JsonNode item, String field) {
        String text = textOrNull(item, field);
        if (text == null || text.isBlank() || text.equals("-")) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private BigDecimal parseDecimal(String text) {
        if (text == null || text.isBlank() || text.equals("-")) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
