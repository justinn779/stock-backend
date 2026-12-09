package tw.justin.stockwash.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.AlpacaProperties;
import tw.justin.stockwash.config.ExternalHttpClients;

/**
 * 透過 Alpaca Market Data API（免費方案為 IEX feed）抓取美股近即時報價。
 */
@Component
public class AlpacaQuoteSource implements QuoteSource {

    private static final Logger log = LoggerFactory.getLogger(AlpacaQuoteSource.class);

    private final AlpacaProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AlpacaQuoteSource(AlpacaProperties properties) {
        this.properties = properties;
        this.restClient = ExternalHttpClients.timeoutBuilder().build();
    }

    @Override
    public String sourceName() {
        return "ALPACA_IEX";
    }

    @Override
    public List<RawQuoteDto> fetch(List<String> symbols) {
        if (symbols.isEmpty()) {
            return List.of();
        }
        if (properties.getApiKeyId().isBlank() || properties.getApiSecretKey().isBlank()) {
            log.warn("尚未設定 ALPACA_API_KEY_ID / ALPACA_API_SECRET_KEY，略過美股報價抓取");
            return List.of();
        }

        String symbolParam = String.join(",", symbols);
        String body = restClient.get()
                .uri(properties.getBaseUrl() + "/v2/stocks/quotes/latest?symbols={symbols}&feed={feed}",
                        symbolParam, properties.getFeed())
                .header("APCA-API-KEY-ID", properties.getApiKeyId())
                .header("APCA-API-SECRET-KEY", properties.getApiSecretKey())
                .retrieve()
                .body(String.class);

        List<RawQuoteDto> result = new ArrayList<>();
        JsonNode root = parseJson(body);
        if (root == null || !root.has("quotes")) {
            log.warn("Alpaca 回應沒有 quotes 欄位：{}", root);
            return result;
        }

        Iterator<Map.Entry<String, JsonNode>> fields = root.get("quotes").fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            RawQuoteDto dto = toDto(entry.getKey(), entry.getValue());
            if (dto != null) {
                result.add(dto);
            }
        }
        return result;
    }

    private RawQuoteDto toDto(String symbol, JsonNode quote) {
        BigDecimal ask = decimalOrNull(quote, "ap");
        BigDecimal bid = decimalOrNull(quote, "bp");
        BigDecimal price = midpoint(bid, ask);
        if (price == null) {
            return null;
        }
        Instant sourceTs = quote.hasNonNull("t") ? Instant.parse(quote.get("t").asText()) : Instant.now();
        return new RawQuoteDto(symbol, "US", sourceName(), price, bid, ask, null, sourceTs);
    }

    private BigDecimal midpoint(BigDecimal bid, BigDecimal ask) {
        if (bid != null && ask != null) {
            return bid.add(ask).divide(BigDecimal.valueOf(2));
        }
        return ask != null ? ask : bid;
    }

    private JsonNode parseJson(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            log.warn("解析 Alpaca 回應失敗：{}", e.getMessage());
            return null;
        }
    }

    private BigDecimal decimalOrNull(JsonNode quote, String field) {
        if (!quote.hasNonNull(field)) {
            return null;
        }
        return BigDecimal.valueOf(quote.get(field).asDouble());
    }
}
