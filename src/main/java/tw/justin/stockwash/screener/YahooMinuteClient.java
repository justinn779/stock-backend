package tw.justin.stockwash.screener;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.SourceProperties;
import tw.justin.stockwash.market.Exchange;

/** Yahoo 的 1 分鐘線，只用來判斷碰到目標與停損的時間，不存檔。 */
@Component
public class YahooMinuteClient {

    private static final Logger log = LoggerFactory.getLogger(YahooMinuteClient.class);
    private static final LocalTime OPEN = LocalTime.of(9, 0);

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String baseUrl;

    public YahooMinuteClient(SourceProperties sources) {
        this.baseUrl = sources.yahooBaseUrl();
        this.restClient = ExternalHttpClients.timeoutBuilder()
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    /** 拿不到或整天沒有任何一分鐘有值時回傳空的 Optional，呼叫端之後再試。 */
    public Optional<List<OutcomeJudge.MinuteBar>> fetch(String code, Exchange exchange, LocalDate date) {
        String symbol = code + exchange.yahooSuffix();
        long from = date.atTime(OPEN).atZone(ClockConfig.TAIPEI).toEpochSecond();
        try {
            String body = restClient.get()
                    .uri(baseUrl + "/v8/finance/chart/{symbol}?interval=1m&period1={from}&period2={to}", symbol, from,
                            from + 5 * 3600)
                    .retrieve().body(String.class);
            List<OutcomeJudge.MinuteBar> bars = parse(objectMapper.readTree(body), date);
            if (bars.isEmpty()) {
                log.warn("Yahoo 沒有 {} {} 的分鐘線", symbol, date);
                return Optional.empty();
            }
            return Optional.of(bars);
        } catch (Exception e) {
            log.warn("Yahoo 分鐘線抓取失敗（{} {}）：{}", symbol, date, e.getMessage());
            return Optional.empty();
        }
    }

    static List<OutcomeJudge.MinuteBar> parse(JsonNode root, LocalDate date) {
        JsonNode result = root.path("chart").path("result").path(0);
        JsonNode times = result.path("timestamp");
        JsonNode quote = result.path("indicators").path("quote").path(0);
        List<OutcomeJudge.MinuteBar> bars = new ArrayList<>();
        for (int i = 0; i < times.size(); i++) {
            ZonedDateTime time = Instant.ofEpochSecond(times.get(i).asLong()).atZone(ClockConfig.TAIPEI);
            JsonNode high = quote.path("high").path(i);
            JsonNode low = quote.path("low").path(i);
            // 空值代表那一分鐘沒有成交
            if (high.isNumber() && low.isNumber() && time.toLocalDate().equals(date)
                    && time.toLocalTime().isBefore(OutcomeJudge.CLOSING_AUCTION)) {
                bars.add(new OutcomeJudge.MinuteBar(time.toLocalTime().withSecond(0), price(high), price(low)));
            }
        }
        return bars;
    }

    /** Yahoo 的價格有浮點誤差（52.3 會變成 52.29999923706055），台股最小單位是 0.01，所以四捨五入到 2 位。 */
    private static BigDecimal price(JsonNode value) {
        return BigDecimal.valueOf(value.asDouble()).setScale(2, RoundingMode.HALF_UP);
    }
}
