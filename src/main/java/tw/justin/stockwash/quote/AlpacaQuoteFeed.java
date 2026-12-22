package tw.justin.stockwash.quote;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.AlpacaProperties;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.schedule.MarketHoursService;

/**
 * Alpaca snapshot，美股的檢查與備援來源。免費方案只有 IEX 一個交易所，買賣價常有一邊是 0，所以只用成交價；
 * prevDailyBar 同樣只有 IEX，不能當比較基準。
 *
 * <p>latestTrade 包含盤前、盤後交易，只採用紐約時間 09:30～16:00 的成交，其他時段當作沒有價格。
 * 否則盤前的成交會被當成今天的價格，收盤後也會拿盤後價和 Yahoo 的收盤價比較。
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
                Instant time = time(trade.path("t").asText(""));
                boolean regular = time != null && isRegularSession(time);
                result.put(code, new SourceQuote(code, QuoteOrigin.ALPACA,
                        regular ? Json.decimal(trade.path("p")) : null, regular ? time : null, null, null));
            }
        }
        return result;
    }

    private static final LocalTime OPEN = LocalTime.of(9, 30);
    /** 收盤那一秒內的成交（例如 16:00:00.3）仍算正規盤。 */
    private static final LocalTime CLOSE = LocalTime.of(16, 0, 1);

    /** 紐約時間平日 09:30～16:00，夏令、冬令時間由時區自動換算。 */
    static boolean isRegularSession(Instant time) {
        ZonedDateTime local = time.atZone(MarketHoursService.NEW_YORK);
        LocalTime clock = local.toLocalTime();
        return !MarketHoursService.isWeekend(local.getDayOfWeek()) && !clock.isBefore(OPEN) && clock.isBefore(CLOSE);
    }

    private static Instant time(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeException e) {
            return null;
        }
    }
}
