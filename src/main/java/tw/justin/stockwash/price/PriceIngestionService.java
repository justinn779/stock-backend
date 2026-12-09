package tw.justin.stockwash.price;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 抓取台股個股每日 OHLC（證交所 STOCK_DAY，逐月查詢，只涵蓋「上市」股票）。
 * 每個追蹤標的回抓近 4 個月，湊出約 60-80 個交易日，MA20/MACD(26) 才有足夠的暖身資料。
 * 上櫃/興櫃目前沒有對應的免費逐日 OHLC 開放資料源，先不支援（與基本面模組相同的已知限制）。
 */
@Service
public class PriceIngestionService {

    private static final Logger log = LoggerFactory.getLogger(PriceIngestionService.class);
    private static final int MONTHS_BACK = 4;
    private static final DateTimeFormatter MONTH_PARAM = DateTimeFormatter.ofPattern("yyyyMM01");

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final PriceHistoryRepository priceHistoryRepository;

    public PriceIngestionService(TrackedSymbolRepository trackedSymbolRepository,
            PriceHistoryRepository priceHistoryRepository) {
        this.trackedSymbolRepository = trackedSymbolRepository;
        this.priceHistoryRepository = priceHistoryRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder()
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    public List<PriceHistoryDto> ingestTwPriceHistory() {
        List<String> twCodes = trackedSymbolRepository.findByMarketOrderByCodeAsc("TW")
                .stream().map(TrackedSymbol::getCode).toList();
        if (twCodes.isEmpty()) {
            return List.of();
        }

        List<PriceHistoryDto> all = new ArrayList<>();
        for (String code : twCodes) {
            List<PriceHistory> saved = ingestOneSymbol(code);
            all.addAll(PriceHistoryDto.fromSeries(saved));
        }
        log.info("個股日成交(OHLC)資料更新完成，共 {} 檔標的", twCodes.size());
        return all;
    }

    private List<PriceHistory> ingestOneSymbol(String code) {
        Instant fetchedAt = Instant.now();
        List<PriceHistory> rows = new ArrayList<>();
        LocalDate cursor = LocalDate.now().withDayOfMonth(1);
        for (int i = 0; i < MONTHS_BACK; i++) {
            String dateParam = cursor.format(MONTH_PARAM);
            try {
                String body = restClient.get()
                        .uri("https://www.twse.com.tw/exchangeReport/STOCK_DAY?response=json&date={date}&stockNo={code}",
                                dateParam, code)
                        .retrieve()
                        .body(String.class);
                JsonNode root = objectMapper.readTree(body);
                if (!"OK".equals(root.path("stat").asText())) {
                    cursor = cursor.minusMonths(1);
                    continue;
                }
                for (JsonNode row : root.path("data")) {
                    PriceHistory parsed = parseRow(code, row, fetchedAt);
                    if (parsed != null) {
                        rows.add(parsed);
                    }
                }
                Thread.sleep(350);
            } catch (Exception e) {
                log.error("抓取 {} 的個股日成交資料失敗（{}）：{}", code, dateParam, e.getMessage());
            }
            cursor = cursor.minusMonths(1);
        }

        rows.sort((a, b) -> a.getTradeDate().compareTo(b.getTradeDate()));
        List<PriceHistory> saved = new ArrayList<>();
        for (PriceHistory row : rows) {
            priceHistoryRepository.deleteByCodeAndTradeDate(row.getCode(), row.getTradeDate());
            saved.add(priceHistoryRepository.save(row));
        }
        return saved;
    }

    private PriceHistory parseRow(String code, JsonNode row, Instant fetchedAt) {
        if (row.size() < 7) {
            return null;
        }
        LocalDate tradeDate = parseRocSlashDate(row.get(0).asText());
        Long volume = parseLong(row.get(1).asText());
        BigDecimal open = parseDecimal(row.get(3).asText());
        BigDecimal high = parseDecimal(row.get(4).asText());
        BigDecimal low = parseDecimal(row.get(5).asText());
        BigDecimal close = parseDecimal(row.get(6).asText());
        if (tradeDate == null || close == null) {
            return null;
        }
        return new PriceHistory(code, tradeDate, open, high, low, close, volume, fetchedAt);
    }

    /** 證交所 STOCK_DAY 的民國日期格式為 "115/12/08"（年/月/日，斜線分隔）。 */
    private LocalDate parseRocSlashDate(String text) {
        try {
            String[] parts = text.trim().split("/");
            int year = Integer.parseInt(parts[0]) + 1911;
            int month = Integer.parseInt(parts[1]);
            int day = Integer.parseInt(parts[2]);
            return LocalDate.of(year, month, day);
        } catch (Exception e) {
            return null;
        }
    }

    private BigDecimal parseDecimal(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace(",", "").trim();
        if (cleaned.isEmpty() || cleaned.equals("--") || cleaned.equals("-")) {
            return null;
        }
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Long parseLong(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace(",", "").trim();
        if (cleaned.isEmpty() || cleaned.equals("--") || cleaned.equals("-")) {
            return null;
        }
        try {
            return Long.parseLong(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public List<PriceHistoryDto> history(String code) {
        List<PriceHistory> history = new ArrayList<>(priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc(code));
        Collections.reverse(history);
        return PriceHistoryDto.fromSeries(history);
    }
}
