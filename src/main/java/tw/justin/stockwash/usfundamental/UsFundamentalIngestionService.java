package tw.justin.stockwash.usfundamental;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;
import tw.justin.stockwash.persistence.UsFundamentalMetric;
import tw.justin.stockwash.persistence.UsFundamentalMetricRepository;

/**
 * 抓取美股個股基本面：SEC EDGAR 的 XBRL companyfacts API（免金鑰，但 User-Agent 要帶可識別的聯絡字串，
 * 不然會被擋 403；這組字串是專案專用的隨機識別碼，不是任何人的真實聯絡方式）。
 * 算出最新一季營收 QoQ/YoY 成長率，以及用 TTM EPS 配最新收盤價算出本益比。殖利率先不做，
 * 各公司股利揭露的 XBRL tag 不統一，硬湊容易算錯，寧可先空著。
 */
@Service
public class UsFundamentalIngestionService {

    private static final Logger log = LoggerFactory.getLogger(UsFundamentalIngestionService.class);
    private static final String USER_AGENT = "stockwash-prototype/1.0 (contact: sw-047e001bb262@stockwash.local)";
    private static final List<String> REVENUE_TAGS = List.of(
            "RevenueFromContractWithCustomerExcludingAssessedTax", "Revenues", "SalesRevenueNet");
    private static final List<String> EPS_TAGS = List.of("EarningsPerShareDiluted", "EarningsPerShareBasic");
    private static final Pattern QUARTER_FRAME = Pattern.compile("^CY(\\d{4})Q([1-4])$");

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final UsFundamentalMetricRepository usFundamentalMetricRepository;
    private final PriceHistoryRepository priceHistoryRepository;

    public UsFundamentalIngestionService(TrackedSymbolRepository trackedSymbolRepository,
            UsFundamentalMetricRepository usFundamentalMetricRepository,
            PriceHistoryRepository priceHistoryRepository) {
        this.trackedSymbolRepository = trackedSymbolRepository;
        this.usFundamentalMetricRepository = usFundamentalMetricRepository;
        this.priceHistoryRepository = priceHistoryRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder().defaultHeader("User-Agent", USER_AGENT).build();
    }

    public List<UsFundamentalMetricDto> ingestUsFundamentals() {
        List<String> codes = trackedSymbolRepository.findByMarketOrderByCodeAsc("US")
                .stream().map(TrackedSymbol::getCode).toList();
        if (codes.isEmpty()) {
            return List.of();
        }

        Map<String, String> cikByTicker = fetchCikMap();
        Instant fetchedAt = Instant.now();
        List<UsFundamentalMetric> toSave = new ArrayList<>();
        for (String code : codes) {
            try {
                UsFundamentalMetric metric = ingestOneSymbol(code, cikByTicker, fetchedAt);
                if (metric != null) {
                    usFundamentalMetricRepository.deleteByCodeAndAsOfDate(metric.getCode(), metric.getAsOfDate());
                    toSave.add(metric);
                }
            } catch (Exception e) {
                log.error("抓取 {} 的美股基本面失敗：{}", code, e.getMessage());
            }
        }
        List<UsFundamentalMetric> saved = usFundamentalMetricRepository.saveAll(toSave);
        log.info("美股基本面資料更新完成，共 {} 檔標的", saved.size());
        return saved.stream().map(UsFundamentalMetricDto::from).toList();
    }

    private UsFundamentalMetric ingestOneSymbol(String code, Map<String, String> cikByTicker, Instant fetchedAt) {
        String cik = cikByTicker.get(code.toUpperCase());
        if (cik == null) {
            log.warn("找不到 {} 對應的 SEC CIK，略過", code);
            return null;
        }

        JsonNode facts;
        try {
            String body = restClient.get()
                    .uri("https://data.sec.gov/api/xbrl/companyfacts/CIK{cik}.json", cik)
                    .retrieve()
                    .body(String.class);
            facts = objectMapper.readTree(body).path("facts").path("us-gaap");
        } catch (Exception e) {
            log.error("抓取 {} (CIK {}) 的 SEC companyfacts 失敗：{}", code, cik, e.getMessage());
            return null;
        }

        List<QuarterFact> revenueFacts = quarterlyFacts(facts, REVENUE_TAGS);
        List<QuarterFact> epsFacts = quarterlyFacts(facts, EPS_TAGS);
        if (revenueFacts.isEmpty()) {
            log.warn("{} 沒有可用的季營收 XBRL 資料，略過", code);
            return null;
        }

        QuarterFact latestRevenue = revenueFacts.get(0);
        BigDecimal qoqPct = pctChangeVsFrame(revenueFacts, latestRevenue, previousQuarterFrame(latestRevenue.frame()));
        BigDecimal yoyPct = pctChangeVsFrame(revenueFacts, latestRevenue, yearAgoFrame(latestRevenue.frame()));

        BigDecimal epsTtm = epsFacts.size() >= 4
                ? epsFacts.subList(0, 4).stream().map(QuarterFact::value).reduce(BigDecimal.ZERO, BigDecimal::add)
                : null;

        BigDecimal latestClose = priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc(code).stream()
                .findFirst().map(p -> p.getClosePrice()).orElse(null);
        BigDecimal peRatio = (epsTtm != null && epsTtm.signum() > 0 && latestClose != null)
                ? latestClose.divide(epsTtm, 4, RoundingMode.HALF_UP)
                : null;

        String periodLabel = latestRevenue.frame().substring(2);
        return new UsFundamentalMetric(code, latestRevenue.end(), peRatio, epsTtm, periodLabel,
                latestRevenue.value().longValue(), qoqPct, yoyPct, fetchedAt);
    }

    private BigDecimal pctChangeVsFrame(List<QuarterFact> facts, QuarterFact latest, String targetFrame) {
        return facts.stream()
                .filter(f -> f.frame().equals(targetFrame))
                .findFirst()
                .map(prior -> pctChange(prior.value(), latest.value()))
                .orElse(null);
    }

    private BigDecimal pctChange(BigDecimal from, BigDecimal to) {
        if (from == null || to == null || from.signum() == 0) {
            return null;
        }
        return to.subtract(from).divide(from, 6, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
    }

    private String previousQuarterFrame(String frame) {
        Matcher m = QUARTER_FRAME.matcher(frame);
        if (!m.matches()) {
            return "";
        }
        int year = Integer.parseInt(m.group(1));
        int quarter = Integer.parseInt(m.group(2));
        return quarter == 1 ? "CY" + (year - 1) + "Q4" : "CY" + year + "Q" + (quarter - 1);
    }

    private String yearAgoFrame(String frame) {
        Matcher m = QUARTER_FRAME.matcher(frame);
        if (!m.matches()) {
            return "";
        }
        int year = Integer.parseInt(m.group(1));
        String quarter = m.group(2);
        return "CY" + (year - 1) + "Q" + quarter;
    }

    /** 從指定的 XBRL tag 清單中取第一個有資料的，過濾出「單季」frame（CYyyyyQn），依結束日期由新到舊排序。 */
    private List<QuarterFact> quarterlyFacts(JsonNode usGaap, List<String> tagCandidates) {
        for (String tag : tagCandidates) {
            JsonNode tagNode = usGaap.path(tag);
            if (tagNode.isMissingNode()) {
                continue;
            }
            Iterator<JsonNode> units = tagNode.path("units").elements();
            Map<String, QuarterFact> byFrame = new HashMap<>();
            while (units.hasNext()) {
                for (JsonNode entry : units.next()) {
                    String frame = entry.path("frame").asText("");
                    if (!QUARTER_FRAME.matcher(frame).matches()) {
                        continue;
                    }
                    String end = entry.path("end").asText("");
                    String filed = entry.path("filed").asText("");
                    QuarterFact existing = byFrame.get(frame);
                    if (existing == null || filed.compareTo(existing.filed()) > 0) {
                        byFrame.put(frame, new QuarterFact(frame, LocalDate.parse(end), filed,
                                BigDecimal.valueOf(entry.path("val").asDouble())));
                    }
                }
            }
            if (!byFrame.isEmpty()) {
                List<QuarterFact> result = new ArrayList<>(byFrame.values());
                result.sort(Comparator.comparing(QuarterFact::end).reversed());
                return result;
            }
        }
        return List.of();
    }

    private Map<String, String> fetchCikMap() {
        Map<String, String> result = new HashMap<>();
        try {
            String body = restClient.get()
                    .uri("https://www.sec.gov/files/company_tickers.json")
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            Iterator<JsonNode> entries = root.elements();
            while (entries.hasNext()) {
                JsonNode entry = entries.next();
                String ticker = entry.path("ticker").asText("").toUpperCase();
                int cik = entry.path("cik_str").asInt(0);
                if (!ticker.isEmpty() && cik > 0) {
                    result.put(ticker, String.format("%010d", cik));
                }
            }
        } catch (Exception e) {
            log.error("抓取 SEC ticker/CIK 對照表失敗：{}", e.getMessage());
        }
        return result;
    }

    private record QuarterFact(String frame, LocalDate end, String filed, BigDecimal value) {
    }
}
