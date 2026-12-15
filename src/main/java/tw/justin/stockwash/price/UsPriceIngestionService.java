package tw.justin.stockwash.price;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.SourceProperties;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 抓取美股個股每日 OHLC：Yahoo Finance 非官方 chart 端點（跟 {@code YahooFinanceQuoteSource} 同一個 API，
 * 不需要金鑰），一次拿近 6 個月的日線，跟台股共用同一張 price_history 表（code 不會撞號，不需要額外欄位區分市場）。
 */
@Service
public class UsPriceIngestionService {

    private static final Logger log = LoggerFactory.getLogger(UsPriceIngestionService.class);
    private static final ZoneId US_MARKET_ZONE = ZoneId.of("America/New_York");

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final PriceHistoryRepository priceHistoryRepository;
    private final String yahooBaseUrl;

    public UsPriceIngestionService(TrackedSymbolRepository trackedSymbolRepository,
            PriceHistoryRepository priceHistoryRepository, SourceProperties sources) {
        this.yahooBaseUrl = sources.yahooBaseUrl();
        this.trackedSymbolRepository = trackedSymbolRepository;
        this.priceHistoryRepository = priceHistoryRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder()
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    public List<PriceHistoryDto> ingestUsPriceHistory() {
        List<String> usCodes = trackedSymbolRepository.findByMarketOrderByCodeAsc("US")
                .stream().map(TrackedSymbol::getCode).toList();
        if (usCodes.isEmpty()) {
            return List.of();
        }

        List<PriceHistoryDto> all = new ArrayList<>();
        for (String code : usCodes) {
            List<PriceHistory> saved = ingestOneSymbol(code);
            all.addAll(PriceHistoryDto.fromSeries(saved));
        }
        log.info("美股個股日線(OHLC)資料更新完成，共 {} 檔標的", usCodes.size());
        return all;
    }

    private List<PriceHistory> ingestOneSymbol(String code) {
        Instant fetchedAt = Instant.now();
        List<PriceHistory> rows = new ArrayList<>();
        try {
            String body = restClient.get()
                    .uri(yahooBaseUrl + "/v8/finance/chart/{symbol}?range=6mo&interval=1d", code)
                    .retrieve()
                    .body(String.class);
            JsonNode result = objectMapper.readTree(body).path("chart").path("result");
            if (!result.isArray() || result.isEmpty()) {
                return rows;
            }
            JsonNode root = result.get(0);
            JsonNode timestamps = root.path("timestamp");
            JsonNode quote = root.path("indicators").path("quote");
            if (!quote.isArray() || quote.isEmpty()) {
                return rows;
            }
            JsonNode q = quote.get(0);
            JsonNode opens = q.path("open");
            JsonNode highs = q.path("high");
            JsonNode lows = q.path("low");
            JsonNode closes = q.path("close");
            JsonNode volumes = q.path("volume");

            for (int i = 0; i < timestamps.size(); i++) {
                BigDecimal close = decimalAt(closes, i);
                if (close == null) {
                    continue;
                }
                LocalDate tradeDate = Instant.ofEpochSecond(timestamps.get(i).asLong()).atZone(US_MARKET_ZONE).toLocalDate();
                rows.add(new PriceHistory(code, tradeDate, decimalAt(opens, i), decimalAt(highs, i), decimalAt(lows, i),
                        close, longAt(volumes, i), fetchedAt));
            }
        } catch (Exception e) {
            log.error("抓取 {} 的美股日線資料失敗：{}", code, e.getMessage());
        }

        rows.sort((a, b) -> a.getTradeDate().compareTo(b.getTradeDate()));
        List<PriceHistory> saved = new ArrayList<>();
        for (PriceHistory row : rows) {
            priceHistoryRepository.deleteByCodeAndTradeDate(row.getCode(), row.getTradeDate());
            saved.add(priceHistoryRepository.save(row));
        }
        return saved;
    }

    private BigDecimal decimalAt(JsonNode array, int index) {
        if (!array.isArray() || index >= array.size() || array.get(index).isNull()) {
            return null;
        }
        return BigDecimal.valueOf(array.get(index).asDouble());
    }

    private Long longAt(JsonNode array, int index) {
        if (!array.isArray() || index >= array.size() || array.get(index).isNull()) {
            return null;
        }
        return array.get(index).asLong();
    }
}
