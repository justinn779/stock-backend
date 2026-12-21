package tw.justin.stockwash.quote;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.AlpacaProperties;
import tw.justin.stockwash.config.ExternalHttpClients;

/**
 * Alpaca snapshot，美股的檢查與備援來源。免費方案只有 IEX 一個交易所，買賣價常有一邊是 0，所以只用成交價；
 * prevDailyBar 同樣只有 IEX，不能當比較基準。
 */
@Component
public class AlpacaQuoteFeed implements QuoteFeed {

    private static final Logger log = LoggerFactory.getLogger(AlpacaQuoteFeed.class);

    private final AlpacaProperties properties;
    private final RestClient http = ExternalHttpClients.quoteBuilder().build();

    public AlpacaQuoteFeed(AlpacaProperties properties) {
        this.properties = properties;
    }

    @Override
    public QuoteOrigin origin() {
        return QuoteOrigin.ALPACA;
    }

    @Override
    public Map<String, SourceQuote> fetch(List<String> codes, Deadline deadline) {
        Map<String, SourceQuote> result = new HashMap<>();
        if (codes.isEmpty() || !deadline.allowsRequest()) {
            return result;
        }
        if (properties.getApiKeyId().isBlank() || properties.getApiSecretKey().isBlank()) {
            log.debug("沒有設定 Alpaca 金鑰，美股只用 Yahoo");
            return result;
        }
        String body = http.get()
                .uri(properties.getBaseUrl() + "/v2/stocks/snapshots?symbols={symbols}&feed={feed}",
                        String.join(",", codes), properties.getFeed())
                .header("APCA-API-KEY-ID", properties.getApiKeyId())
                .header("APCA-API-SECRET-KEY", properties.getApiSecretKey())
                .retrieve().body(String.class);
        JsonNode root = Json.parse(body);
        for (String code : codes) {
            JsonNode trade = root.path(code).path("latestTrade");
            if (trade.isObject()) {
                result.put(code, new SourceQuote(code, QuoteOrigin.ALPACA, Json.decimal(trade.path("p")),
                        time(trade.path("t").asText("")), null, null));
            }
        }
        return result;
    }

    private static Instant time(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeException e) {
            return null;
        }
    }
}
