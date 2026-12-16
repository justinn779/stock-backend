package tw.justin.stockwash.marketindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.SourceProperties;
import tw.justin.stockwash.persistence.IndexPriceHistory;
import tw.justin.stockwash.persistence.IndexPriceHistoryRepository;

/**
 * 抓取台股加權指數（TAIEX）每日收盤：證交所「每月市場成交資訊」（rwd/zh/afterTrading/FMTQIK），
 * 只有收盤值與漲跌點數，沒有開高低；逐月查詢，回抓約 14 個月湊出 MA_YEAR(約252個交易日) 需要的暖身資料。
 * 與 T86 一樣需要先熱身拿首頁 cookie，否則會被當機器人擋掉。
 */
@Service
public class IndexPriceIngestionService {

    private static final Logger log = LoggerFactory.getLogger(IndexPriceIngestionService.class);
    private static final String TAIEX_CODE = "TAIEX";
    private static final int MONTHS_BACK = 14;
    private static final DateTimeFormatter MONTH_PARAM = DateTimeFormatter.ofPattern("yyyyMM01");

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final IndexPriceHistoryRepository indexPriceHistoryRepository;
    private final String twseBaseUrl;
    private final Clock clock;

    public IndexPriceIngestionService(IndexPriceHistoryRepository indexPriceHistoryRepository,
            SourceProperties sources, Clock clock) {
        this.twseBaseUrl = sources.twseBaseUrl();
        this.clock = clock;
        this.indexPriceHistoryRepository = indexPriceHistoryRepository;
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

    public List<IndexPriceHistory> ingestTaiexHistory() {
        try {
            restClient.get().uri(twseBaseUrl + "/zh/").retrieve().toBodilessEntity();
        } catch (Exception e) {
            log.warn("大盤指數：熱身取得 cookie 失敗：{}", e.getMessage());
        }

        List<IndexPriceHistory> all = new ArrayList<>();
        Instant fetchedAt = Instant.now();
        LocalDate cursor = LocalDate.now(clock).withDayOfMonth(1);
        for (int i = 0; i < MONTHS_BACK; i++) {
            String dateParam = cursor.format(MONTH_PARAM);
            try {
                String body = restClient.get()
                        .uri(twseBaseUrl + "/rwd/zh/afterTrading/FMTQIK?date={date}&response=json", dateParam)
                        .retrieve()
                        .body(String.class);
                JsonNode root = objectMapper.readTree(body);
                if (!"OK".equals(root.path("stat").asText())) {
                    cursor = cursor.minusMonths(1);
                    continue;
                }
                for (JsonNode row : root.path("data")) {
                    LocalDate tradeDate = parseRocDate(row.get(0).asText());
                    BigDecimal close = parseDecimal(row.get(4).asText());
                    BigDecimal change = parseDecimal(row.get(5).asText());
                    if (tradeDate == null || close == null) {
                        continue;
                    }
                    indexPriceHistoryRepository.deleteByIndexCodeAndTradeDate(TAIEX_CODE, tradeDate);
                    all.add(new IndexPriceHistory(TAIEX_CODE, tradeDate, close, change, fetchedAt));
                }
            } catch (Exception e) {
                log.error("大盤指數：{} 月份抓取失敗：{}", dateParam, e.getMessage());
            }
            cursor = cursor.minusMonths(1);
        }
        List<IndexPriceHistory> saved = indexPriceHistoryRepository.saveAll(all);
        log.info("大盤指數(TAIEX)歷史資料更新完成，共 {} 筆", saved.size());
        return saved;
    }

    private LocalDate parseRocDate(String rocDate) {
        try {
            String[] parts = rocDate.trim().split("/");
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
        if (cleaned.isEmpty() || cleaned.equals("-") || cleaned.equals("X")) {
            return null;
        }
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
