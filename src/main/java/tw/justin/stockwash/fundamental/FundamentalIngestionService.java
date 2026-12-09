package tw.justin.stockwash.fundamental;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.FundamentalMetricRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 抓取台股個股基本面資料：本益比/殖利率/股價淨值比（證交所 OpenAPI BWIBBU_ALL，每日）
 * 與最新月營收（證交所 OpenAPI t187ap05_L，每月）。這兩個都是「上市」資料，上櫃/興櫃標的抓不到。
 */
@Service
public class FundamentalIngestionService {

    private static final Logger log = LoggerFactory.getLogger(FundamentalIngestionService.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final FundamentalMetricRepository fundamentalMetricRepository;

    public FundamentalIngestionService(TrackedSymbolRepository trackedSymbolRepository,
            FundamentalMetricRepository fundamentalMetricRepository) {
        this.trackedSymbolRepository = trackedSymbolRepository;
        this.fundamentalMetricRepository = fundamentalMetricRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder()
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    public List<FundamentalMetricDto> ingestTwFundamentals() {
        List<String> twCodes = trackedSymbolRepository.findByMarketOrderByCodeAsc("TW")
                .stream().map(TrackedSymbol::getCode).toList();
        if (twCodes.isEmpty()) {
            return List.of();
        }

        Map<String, ValuationRow> valuationByCode = fetchValuation();
        Map<String, RevenueRow> revenueByCode = fetchMonthlyRevenue();

        LocalDate asOfDate = valuationByCode.values().stream()
                .map(ValuationRow::date)
                .findFirst()
                .orElse(LocalDate.now());
        Instant fetchedAt = Instant.now();

        List<FundamentalMetric> toSave = new ArrayList<>();
        for (String code : twCodes) {
            ValuationRow valuation = valuationByCode.get(code);
            RevenueRow revenue = revenueByCode.get(code);
            if (valuation == null && revenue == null) {
                continue;
            }
            fundamentalMetricRepository.deleteByCodeAndAsOfDate(code, asOfDate);
            toSave.add(new FundamentalMetric(code, asOfDate,
                    valuation != null ? valuation.peRatio() : null,
                    valuation != null ? valuation.dividendYield() : null,
                    valuation != null ? valuation.pbRatio() : null,
                    revenue != null ? revenue.yearMonth() : null,
                    revenue != null ? revenue.monthlyRevenue() : null,
                    revenue != null ? revenue.momPct() : null,
                    revenue != null ? revenue.yoyPct() : null,
                    fetchedAt));
        }
        List<FundamentalMetric> saved = fundamentalMetricRepository.saveAll(toSave);
        log.info("基本面資料更新完成，共 {} 筆（資料日 {}）", saved.size(), asOfDate);
        return saved.stream().map(FundamentalMetricDto::from).toList();
    }

    private Map<String, ValuationRow> fetchValuation() {
        try {
            String body = restClient.get()
                    .uri("https://openapi.twse.com.tw/v1/exchangeReport/BWIBBU_ALL")
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            Map<String, ValuationRow> byCode = new HashMap<>();
            for (JsonNode row : root) {
                String code = row.path("Code").asText().trim();
                LocalDate date = parseMinguoDate(row.path("Date").asText());
                BigDecimal peRatio = parseDecimal(row.path("PEratio").asText());
                BigDecimal dividendYield = parseDecimal(row.path("DividendYield").asText());
                BigDecimal pbRatio = parseDecimal(row.path("PBratio").asText());
                byCode.put(code, new ValuationRow(date, peRatio, dividendYield, pbRatio));
            }
            return byCode;
        } catch (Exception e) {
            log.error("抓取本益比/殖利率/淨值比(BWIBBU_ALL)失敗：{}", e.getMessage());
            return Map.of();
        }
    }

    private Map<String, RevenueRow> fetchMonthlyRevenue() {
        try {
            String body = restClient.get()
                    .uri("https://openapi.twse.com.tw/v1/opendata/t187ap05_L")
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            Map<String, RevenueRow> byCode = new HashMap<>();
            for (JsonNode row : root) {
                String code = row.path("公司代號").asText().trim();
                String yearMonth = row.path("資料年月").asText().trim();
                Long monthlyRevenue = parseLong(row.path("營業收入-當月營收").asText());
                BigDecimal momPct = parseDecimal(row.path("營業收入-上月比較增減(%)").asText());
                BigDecimal yoyPct = parseDecimal(row.path("營業收入-去年同月增減(%)").asText());
                byCode.put(code, new RevenueRow(yearMonth, monthlyRevenue, momPct, yoyPct));
            }
            return byCode;
        } catch (Exception e) {
            log.error("抓取每月營收(t187ap05_L)失敗：{}", e.getMessage());
            return Map.of();
        }
    }

    /** 證交所民國日期格式 YYYMMDD（如 1151207 = 115 年 12 月 07 日）。 */
    private LocalDate parseMinguoDate(String text) {
        if (text == null || text.isBlank()) {
            return LocalDate.now();
        }
        try {
            int len = text.length();
            int year = Integer.parseInt(text.substring(0, len - 4)) + 1911;
            int month = Integer.parseInt(text.substring(len - 4, len - 2));
            int day = Integer.parseInt(text.substring(len - 2));
            return LocalDate.of(year, month, day);
        } catch (Exception e) {
            return LocalDate.now();
        }
    }

    private BigDecimal parseDecimal(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace(",", "").trim();
        if (cleaned.isEmpty() || cleaned.equals("-") || cleaned.equalsIgnoreCase("NaN")) {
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
        if (cleaned.isEmpty() || cleaned.equals("-")) {
            return null;
        }
        try {
            return Long.parseLong(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record ValuationRow(LocalDate date, BigDecimal peRatio, BigDecimal dividendYield, BigDecimal pbRatio) {
    }

    private record RevenueRow(String yearMonth, Long monthlyRevenue, BigDecimal momPct, BigDecimal yoyPct) {
    }
}
