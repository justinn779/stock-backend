package tw.justin.stockwash.macro;

import java.io.BufferedReader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.persistence.UsMacroIndicator;
import tw.justin.stockwash.persistence.UsMacroIndicatorRepository;

/**
 * 美股總經指標，全部來自 FRED 免金鑰的 CSV 下載端點（fredgraph.csv）：
 * 領先＝USALOLITOAASTSAM（OECD 美國綜合領先指標，amplitude adjusted）、
 * 同時＝USPHCI（Philadelphia Fed 同時經濟活動指數）、
 * 落後＝UNRATE（失業率，教科書等級的落後指標，方向跟其他兩者相反：上升代表走弱）。
 */
@Service
public class UsMacroIngestionService {

    private static final Logger log = LoggerFactory.getLogger(UsMacroIngestionService.class);
    private static final String LEADING_SERIES = "USALOLITOAASTSAM";
    private static final String COINCIDENT_SERIES = "USPHCI";
    private static final String UNEMPLOYMENT_SERIES = "UNRATE";
    private static final int MONTHS = 24;

    private final RestClient restClient;
    private final UsMacroIndicatorRepository usMacroIndicatorRepository;

    public UsMacroIngestionService(UsMacroIndicatorRepository usMacroIndicatorRepository) {
        this.usMacroIndicatorRepository = usMacroIndicatorRepository;
        // FRED 的伺服器對 Java HttpClient 預設協商的 HTTP/2 連線常丟 RST_STREAM，強制走 HTTP/1.1 才穩定。
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(20));
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    public List<UsMacroIndicatorDto> ingestUsMacroIndicators() {
        Map<String, BigDecimal> leading = fetchSeries(LEADING_SERIES);
        Map<String, BigDecimal> coincident = fetchSeries(COINCIDENT_SERIES);
        Map<String, BigDecimal> unemployment = fetchSeries(UNEMPLOYMENT_SERIES);

        List<String> months = new ArrayList<>(leading.keySet());
        months.retainAll(coincident.keySet());
        months.sort(String::compareTo);
        if (months.size() > MONTHS) {
            months = months.subList(months.size() - MONTHS, months.size());
        }

        Instant fetchedAt = Instant.now();
        List<UsMacroIndicator> toSave = new ArrayList<>();
        for (String yearMonth : months) {
            toSave.add(new UsMacroIndicator(yearMonth, leading.get(yearMonth), coincident.get(yearMonth),
                    unemployment.get(yearMonth), fetchedAt));
        }

        usMacroIndicatorRepository.deleteAll();
        List<UsMacroIndicator> saved = usMacroIndicatorRepository.saveAll(toSave);
        log.info("美股總經指標更新完成，共 {} 筆", saved.size());
        return saved.stream()
                .sorted((a, b) -> a.getYearMonth().compareTo(b.getYearMonth()))
                .map(UsMacroIndicatorDto::from)
                .toList();
    }

    private Map<String, BigDecimal> fetchSeries(String seriesId) {
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        try {
            String csv = restClient.get()
                    .uri("https://fred.stlouisfed.org/graph/fredgraph.csv?id={id}", seriesId)
                    .retrieve()
                    .body(String.class);
            try (BufferedReader reader = new BufferedReader(new StringReader(csv))) {
                String header = reader.readLine();
                if (header == null) {
                    return result;
                }
                String line;
                while ((line = reader.readLine()) != null) {
                    int comma = line.indexOf(',');
                    if (comma < 0) {
                        continue;
                    }
                    String date = line.substring(0, comma).trim();
                    String valueText = line.substring(comma + 1).trim();
                    if (date.length() < 7 || valueText.isEmpty() || valueText.equals(".")) {
                        continue;
                    }
                    String yearMonth = date.substring(0, 7).replace("-", "");
                    try {
                        result.put(yearMonth, new BigDecimal(valueText));
                    } catch (NumberFormatException ignored) {
                        // 跳過無法解析的列
                    }
                }
            }
        } catch (Exception e) {
            log.error("抓取 FRED 序列 {} 失敗：{}", seriesId, e.getMessage());
        }
        return result;
    }
}
