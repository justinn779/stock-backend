package tw.justin.stockwash.quote;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.SourceProperties;
import tw.justin.stockwash.schedule.MarketHoursService;

/** Yahoo Finance 非官方的 chart 端點，美股的主要來源。 */
@Component
public class YahooQuoteFeed implements QuoteFeed {

    private static final Logger log = LoggerFactory.getLogger(YahooQuoteFeed.class);
    private static final int MAX_CONSECUTIVE_FAILURES = 2;

    private final RestClient http = ExternalHttpClients.quoteBuilder().build();
    private final String baseUrl;

    public YahooQuoteFeed(SourceProperties sources) {
        this.baseUrl = sources.yahooBaseUrl();
    }

    @Override
    public QuoteOrigin origin() {
        return QuoteOrigin.YAHOO;
    }

    @Override
    public Map<String, SourceQuote> fetch(List<String> codes, Deadline deadline) {
        Map<String, SourceQuote> result = new HashMap<>();
        int failures = 0;
        for (String code : codes) {
            if (failures >= MAX_CONSECUTIVE_FAILURES || !deadline.allowsRequest()) {
                log.warn("Yahoo 這一輪只抓了 {}/{} 檔", result.size(), codes.size());
                break;
            }
            try {
                String body = http.get().uri(baseUrl + "/v8/finance/chart/{code}", code).retrieve()
                        .body(String.class);
                result.put(code, toQuote(code, Json.parse(body).path("chart").path("result").path(0).path("meta")));
                failures = 0;
            } catch (HttpClientErrorException.NotFound e) {
                log.debug("Yahoo 沒有 {}", code);
                failures = 0;
            } catch (RuntimeException e) {
                log.warn("Yahoo 抓取 {} 失敗：{}", code, e.getMessage());
                failures++;
            }
        }
        return result;
    }

    private static SourceQuote toQuote(String code, JsonNode meta) {
        Instant tradeTime = seconds(meta.path("regularMarketTime"));
        // previousClose 是「圖表顯示的那一天」的前一日收盤，那一天不一定是最近成交的日子
        Instant session = seconds(meta.path("tradingPeriods").path(0).path(0).path("start"));
        return new SourceQuote(code, QuoteOrigin.YAHOO, Json.decimal(meta.path("regularMarketPrice")), tradeTime,
                Json.decimal(meta.path("previousClose")), newYorkDate(session == null ? tradeTime : session));
    }

    private static Instant seconds(JsonNode node) {
        return node.asLong() <= 0 ? null : Instant.ofEpochSecond(node.asLong());
    }

    private static LocalDate newYorkDate(Instant instant) {
        return instant == null ? null : instant.atZone(MarketHoursService.NEW_YORK).toLocalDate();
    }
}
