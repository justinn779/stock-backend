package tw.justin.stockwash.chip;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.ChipMetricRepository;
import tw.justin.stockwash.persistence.MarketChipSummary;
import tw.justin.stockwash.persistence.MarketChipSummaryRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 抓取台股個股籌碼面資料：三大法人買賣超（證交所 T86 日報）與融資融券餘額（證交所 OpenAPI MI_MARGN）。
 * 這兩個都是「集中市場」（上市）資料，上櫃/興櫃標的目前抓不到，籌碼面欄位會是 null。
 * 同一次抓取順便把 T86／MI_MARGN 的「全市場」資料（不只自選股）加總成大盤籌碼彙總，
 * 給智慧單的大盤層級條件用，不用額外多打一次外部 API。
 */
@Service
public class ChipIngestionService {

    private static final Logger log = LoggerFactory.getLogger(ChipIngestionService.class);
    private static final DateTimeFormatter T86_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final ChipMetricRepository chipMetricRepository;
    private final MarketChipSummaryRepository marketChipSummaryRepository;

    public ChipIngestionService(TrackedSymbolRepository trackedSymbolRepository,
            ChipMetricRepository chipMetricRepository,
            MarketChipSummaryRepository marketChipSummaryRepository) {
        this.trackedSymbolRepository = trackedSymbolRepository;
        this.chipMetricRepository = chipMetricRepository;
        this.marketChipSummaryRepository = marketChipSummaryRepository;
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

    public List<ChipMetricDto> ingestTwChipData() {
        List<String> twCodes = trackedSymbolRepository.findByMarketOrderByCodeAsc("TW")
                .stream().map(TrackedSymbol::getCode).toList();
        if (twCodes.isEmpty()) {
            return List.of();
        }

        InstitutionalResult institutional = fetchInstitutionalNetBuy();
        Map<String, MarginRow> marginByCode = fetchMarginBalance();

        LocalDate tradeDate = institutional.tradeDate() != null ? institutional.tradeDate() : LocalDate.now(TAIPEI);
        Instant fetchedAt = Instant.now();

        List<ChipMetric> toSave = new ArrayList<>();
        for (String code : twCodes) {
            InstitutionalRow inst = institutional.byCode().get(code);
            MarginRow margin = marginByCode.get(code);
            if (inst == null && margin == null) {
                continue;
            }
            chipMetricRepository.deleteByCodeAndTradeDate(code, tradeDate);
            toSave.add(new ChipMetric(code, tradeDate,
                    inst != null ? inst.foreignNet() : null,
                    inst != null ? inst.trustNet() : null,
                    inst != null ? inst.dealerNet() : null,
                    inst != null ? inst.institutionalNet() : null,
                    margin != null ? margin.marginBalance() : null,
                    margin != null ? margin.marginBalanceChange() : null,
                    margin != null ? margin.shortBalance() : null,
                    margin != null ? margin.shortBalanceChange() : null,
                    fetchedAt));
        }
        List<ChipMetric> saved = chipMetricRepository.saveAll(toSave);
        log.info("籌碼面資料更新完成，共 {} 筆（交易日 {}）", saved.size(), tradeDate);

        saveMarketSummary(tradeDate, institutional.byCode().values(), marginByCode.values(), fetchedAt);

        return saved.stream().map(ChipMetricDto::from).toList();
    }

    private void saveMarketSummary(LocalDate tradeDate, java.util.Collection<InstitutionalRow> institutionalRows,
            java.util.Collection<MarginRow> marginRows, Instant fetchedAt) {
        if (institutionalRows.isEmpty() && marginRows.isEmpty()) {
            return;
        }
        long foreignNet = 0;
        long trustNet = 0;
        long dealerNet = 0;
        long institutionalNet = 0;
        for (InstitutionalRow row : institutionalRows) {
            foreignNet += row.foreignNet() != null ? row.foreignNet() : 0;
            trustNet += row.trustNet() != null ? row.trustNet() : 0;
            dealerNet += row.dealerNet() != null ? row.dealerNet() : 0;
            institutionalNet += row.institutionalNet() != null ? row.institutionalNet() : 0;
        }
        long marginTotal = 0;
        long marginChangeTotal = 0;
        for (MarginRow row : marginRows) {
            marginTotal += row.marginBalance() != null ? row.marginBalance() : 0;
            marginChangeTotal += row.marginBalanceChange() != null ? row.marginBalanceChange() : 0;
        }
        marketChipSummaryRepository.deleteByMarketAndTradeDate("TW", tradeDate);
        MarketChipSummary summary = new MarketChipSummary("TW", tradeDate, foreignNet, trustNet, dealerNet,
                institutionalNet, marginTotal, marginChangeTotal, fetchedAt);
        marketChipSummaryRepository.save(summary);
        log.info("大盤籌碼彙總更新完成（交易日 {}）：外資合計 {}、融資餘額合計 {}", tradeDate, foreignNet, marginTotal);
    }

    private InstitutionalResult fetchInstitutionalNetBuy() {
        try {
            // T86 若沒有先帶著首頁的 session cookie 呼叫，會被判定為機器人，
            // 回應 stat 為「查無資料」的假訊息（不是真的 HTTP 錯誤），需要先熱身一次拿 cookie。
            restClient.get().uri("https://www.twse.com.tw/zh/").retrieve().toBodilessEntity();

            String date = LocalDate.now(TAIPEI).format(T86_DATE_FORMAT);
            String body = restClient.get()
                    .uri("https://www.twse.com.tw/rwd/zh/fund/T86?response=json&date={date}&selectType=ALL", date)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            if (!"OK".equals(root.path("stat").asText())) {
                log.warn("T86 三大法人買賣超今日尚無資料（stat={}）", root.path("stat").asText());
                return new InstitutionalResult(Map.of(), null);
            }
            LocalDate tradeDate = LocalDate.parse(root.path("date").asText(), T86_DATE_FORMAT);
            Map<String, InstitutionalRow> byCode = new HashMap<>();
            for (JsonNode row : root.path("data")) {
                String code = row.get(0).asText().trim();
                Long foreignNet = parseSignedNumber(row.get(4).asText());
                Long trustNet = parseSignedNumber(row.get(10).asText());
                Long dealerNet = parseSignedNumber(row.get(11).asText());
                Long institutionalNet = parseSignedNumber(row.get(18).asText());
                byCode.put(code, new InstitutionalRow(foreignNet, trustNet, dealerNet, institutionalNet));
            }
            return new InstitutionalResult(byCode, tradeDate);
        } catch (Exception e) {
            log.error("抓取三大法人買賣超(T86)失敗：{}", e.getMessage());
            return new InstitutionalResult(Map.of(), null);
        }
    }

    private Map<String, MarginRow> fetchMarginBalance() {
        try {
            String body = restClient.get()
                    .uri("https://openapi.twse.com.tw/v1/exchangeReport/MI_MARGN")
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            Map<String, MarginRow> byCode = new HashMap<>();
            for (JsonNode row : root) {
                String code = row.path("股票代號").asText().trim();
                Long marginToday = parseSignedNumber(row.path("融資今日餘額").asText());
                Long marginPrev = parseSignedNumber(row.path("融資前日餘額").asText());
                Long shortToday = parseSignedNumber(row.path("融券今日餘額").asText());
                Long shortPrev = parseSignedNumber(row.path("融券前日餘額").asText());
                Long marginChange = (marginToday != null && marginPrev != null) ? marginToday - marginPrev : null;
                Long shortChange = (shortToday != null && shortPrev != null) ? shortToday - shortPrev : null;
                byCode.put(code, new MarginRow(marginToday, marginChange, shortToday, shortChange));
            }
            return byCode;
        } catch (Exception e) {
            log.error("抓取融資融券餘額(MI_MARGN)失敗：{}", e.getMessage());
            return Map.of();
        }
    }

    private Long parseSignedNumber(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace(",", "").trim();
        if (cleaned.isEmpty() || cleaned.equals("-") || cleaned.equals("X")) {
            return null;
        }
        try {
            return Long.parseLong(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record InstitutionalRow(Long foreignNet, Long trustNet, Long dealerNet, Long institutionalNet) {
    }

    private record InstitutionalResult(Map<String, InstitutionalRow> byCode, LocalDate tradeDate) {
    }

    private record MarginRow(Long marginBalance, Long marginBalanceChange, Long shortBalance,
            Long shortBalanceChange) {
    }
}
