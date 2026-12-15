package tw.justin.stockwash.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.SourceProperties;

/**
 * 美股第二來源，不需要金鑰：打 Yahoo Finance 非官方的 chart 端點，
 * 用來跟 Alpaca 交叉比對洗價。沒有官方文件、沒有 SLA。
 */
@Component
public class YahooFinanceQuoteSource implements QuoteSource {

    private static final Logger log = LoggerFactory.getLogger(YahooFinanceQuoteSource.class);

    private final RestClient restClient = ExternalHttpClients.timeoutBuilder()
            .defaultHeader("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String baseUrl;

    public YahooFinanceQuoteSource(SourceProperties sources) {
        this.baseUrl = sources.yahooBaseUrl();
    }

    @Override
    public String sourceName() {
        return "YAHOO_US";
    }

    @Override
    public List<RawQuoteDto> fetch(List<String> symbols) {
        List<RawQuoteDto> result = new ArrayList<>();
        for (String symbol : symbols) {
            RawQuoteDto dto = fetchOne(symbol);
            if (dto != null) {
                result.add(dto);
            }
        }
        return result;
    }

    private RawQuoteDto fetchOne(String symbol) {
        try {
            String body = restClient.get()
                    .uri(baseUrl + "/v8/finance/chart/{symbol}", symbol)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            JsonNode result = root.path("chart").path("result");
            if (!result.isArray() || result.isEmpty()) {
                return null;
            }
            JsonNode meta = result.get(0).path("meta");
            if (!meta.hasNonNull("regularMarketPrice")) {
                return null;
            }
            BigDecimal price = BigDecimal.valueOf(meta.get("regularMarketPrice").asDouble());
            Long volume = meta.hasNonNull("regularMarketVolume") ? meta.get("regularMarketVolume").asLong() : null;
            Instant ts = meta.hasNonNull("regularMarketTime")
                    ? Instant.ofEpochSecond(meta.get("regularMarketTime").asLong())
                    : Instant.now();
            return new RawQuoteDto(symbol, "US", sourceName(), price, null, null, volume, ts);
        } catch (Exception e) {
            log.warn("Yahoo Finance 抓取 {} 失敗：{}", symbol, e.getMessage());
            return null;
        }
    }
}
