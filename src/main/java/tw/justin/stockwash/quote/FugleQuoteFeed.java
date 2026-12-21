package tw.justin.stockwash.quote;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.FugleProperties;

/** 富果 REST 日內行情，台股的主要來源。免費方案每分鐘 60 次，每檔一次請求。 */
@Component
public class FugleQuoteFeed implements QuoteFeed {

    private static final Logger log = LoggerFactory.getLogger(FugleQuoteFeed.class);
    private static final int REQUESTS_PER_MINUTE = 50;
    private static final int MAX_CONSECUTIVE_FAILURES = 2;

    private final FugleProperties properties;
    private final RestClient http = ExternalHttpClients.quoteBuilder().build();
    /** 最近一分鐘內送出請求的時間。 */
    private final Deque<Long> sent = new ArrayDeque<>();

    public FugleQuoteFeed(FugleProperties properties) {
        this.properties = properties;
    }

    @Override
    public QuoteOrigin origin() {
        return QuoteOrigin.FUGLE;
    }

    @Override
    public synchronized Map<String, SourceQuote> fetch(List<String> codes, Deadline deadline) {
        Map<String, SourceQuote> result = new HashMap<>();
        if (properties.getApiKey().isBlank()) {
            log.debug("沒有設定 FUGLE_API_KEY，台股只用 MIS");
            return result;
        }
        int failures = 0;
        for (String code : codes) {
            if (failures >= MAX_CONSECUTIVE_FAILURES || !deadline.allowsRequest() || !withinRateLimit()) {
                log.warn("富果這一輪只抓了 {}/{} 檔，其他改用 MIS", result.size(), codes.size());
                break;
            }
            try {
                String body = http.get().uri(properties.getBaseUrl() + "/intraday/quote/{code}", code)
                        .header("X-API-KEY", properties.getApiKey()).retrieve().body(String.class);
                result.put(code, toQuote(code, Json.parse(body)));
                failures = 0;
            } catch (HttpClientErrorException.NotFound e) {
                log.debug("富果沒有 {}", code);
                failures = 0;
            } catch (HttpClientErrorException e) {
                int status = e.getStatusCode().value();
                log.warn("富果拒絕 {} 的請求（HTTP {}）", code, status);
                if (status == 401 || status == 403 || status == 429) {
                    break; // 每一檔都會一樣，這一輪改用 MIS
                }
                failures++;
            } catch (RuntimeException e) {
                log.warn("富果抓取 {} 失敗：{}", code, e.getMessage());
                failures++;
            }
        }
        return result;
    }

    private boolean withinRateLimit() {
        long now = System.nanoTime();
        while (!sent.isEmpty() && now - sent.peekFirst() >= TimeUnit.MINUTES.toNanos(1)) {
            sent.removeFirst();
        }
        if (sent.size() >= REQUESTS_PER_MINUTE) {
            return false;
        }
        sent.addLast(now);
        return true;
    }

    /** lastPrice 含試撮，不能用。previousClose 沒有扣除權息，要用 referencePrice。 */
    private static SourceQuote toQuote(String code, JsonNode root) {
        JsonNode trade = root.path("lastTrade");
        boolean hasTrade = Json.decimal(trade.path("price")) != null && trade.path("time").asLong() > 0;
        return new SourceQuote(code, QuoteOrigin.FUGLE,
                Json.decimal(hasTrade ? trade.path("price") : root.path("closePrice")),
                micros((hasTrade ? trade.path("time") : root.path("closeTime")).asLong()),
                Json.decimal(root.path("referencePrice")), date(root.path("date").asText("")));
    }

    private static Instant micros(long value) {
        return value <= 0 ? null : Instant.EPOCH.plus(value, ChronoUnit.MICROS);
    }

    private static LocalDate date(String text) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeException e) {
            return null;
        }
    }
}
