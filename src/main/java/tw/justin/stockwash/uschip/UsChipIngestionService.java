package tw.justin.stockwash.uschip;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;
import tw.justin.stockwash.persistence.UsChipMetric;
import tw.justin.stockwash.persistence.UsChipMetricRepository;

/**
 * 美股籌碼面：抓近 {@link #WINDOW_DAYS} 天內該公司內部人申報的 Form 4，
 * 只看公開市場買進（transactionCode=P）/賣出（transactionCode=S）這兩種，
 * 彙總成淨買賣超股數與買賣申報家數，當作籌碼面訊號的替代品（見 {@link UsChipMetric} 類別註解）。
 */
@Service
public class UsChipIngestionService {

    private static final Logger log = LoggerFactory.getLogger(UsChipIngestionService.class);
    private static final String USER_AGENT = "stockwash-prototype/1.0 (contact: sw-047e001bb262@stockwash.local)";
    private static final int WINDOW_DAYS = 90;
    private static final int MAX_FILINGS_PER_SYMBOL = 20;

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final UsChipMetricRepository usChipMetricRepository;

    public UsChipIngestionService(TrackedSymbolRepository trackedSymbolRepository,
            UsChipMetricRepository usChipMetricRepository) {
        this.trackedSymbolRepository = trackedSymbolRepository;
        this.usChipMetricRepository = usChipMetricRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder().defaultHeader("User-Agent", USER_AGENT).build();
    }

    public List<UsChipMetricDto> ingestUsChip() {
        List<String> codes = trackedSymbolRepository.findByMarketOrderByCodeAsc("US")
                .stream().map(TrackedSymbol::getCode).toList();
        if (codes.isEmpty()) {
            return List.of();
        }

        Map<String, String> cikByTicker = fetchCikMap();
        LocalDate asOfDate = LocalDate.now();
        Instant fetchedAt = Instant.now();
        List<UsChipMetric> toSave = new ArrayList<>();
        for (String code : codes) {
            try {
                UsChipMetric metric = ingestOneSymbol(code, cikByTicker, asOfDate, fetchedAt);
                if (metric != null) {
                    usChipMetricRepository.deleteByCodeAndAsOfDate(code, asOfDate);
                    toSave.add(metric);
                }
            } catch (Exception e) {
                log.error("抓取 {} 的美股籌碼面(內部人申報)失敗：{}", code, e.getMessage());
            }
        }
        List<UsChipMetric> saved = usChipMetricRepository.saveAll(toSave);
        log.info("美股籌碼面資料更新完成，共 {} 檔標的", saved.size());
        return saved.stream().map(UsChipMetricDto::from).toList();
    }

    private UsChipMetric ingestOneSymbol(String code, Map<String, String> cikByTicker, LocalDate asOfDate,
            Instant fetchedAt) throws Exception {
        String cik = cikByTicker.get(code.toUpperCase());
        if (cik == null) {
            log.warn("找不到 {} 對應的 SEC CIK，略過", code);
            return null;
        }
        String cikNoLeadingZeros = String.valueOf(Long.parseLong(cik));

        JsonNode recent;
        try {
            String body = restClient.get()
                    .uri("https://data.sec.gov/submissions/CIK{cik}.json", cik)
                    .retrieve()
                    .body(String.class);
            recent = objectMapper.readTree(body).path("filings").path("recent");
        } catch (Exception e) {
            log.error("抓取 {} (CIK {}) 的 SEC submissions 失敗：{}", code, cik, e.getMessage());
            return null;
        }

        JsonNode forms = recent.path("form");
        JsonNode accessionNumbers = recent.path("accessionNumber");
        JsonNode filingDates = recent.path("filingDate");
        JsonNode primaryDocuments = recent.path("primaryDocument");

        LocalDate cutoff = asOfDate.minusDays(WINDOW_DAYS);
        long buyShares = 0;
        long sellShares = 0;
        Set<String> buyFilings = new HashSet<>();
        Set<String> sellFilings = new HashSet<>();
        int scanned = 0;

        for (int i = 0; i < forms.size() && scanned < MAX_FILINGS_PER_SYMBOL; i++) {
            if (!"4".equals(forms.get(i).asText())) {
                continue;
            }
            LocalDate filingDate = LocalDate.parse(filingDates.get(i).asText());
            if (filingDate.isBefore(cutoff)) {
                break;
            }
            scanned++;
            String accession = accessionNumbers.get(i).asText();
            String accessionNoDashes = accession.replace("-", "");
            String primaryDocument = primaryDocuments.get(i).asText();
            String basename = primaryDocument.contains("/")
                    ? primaryDocument.substring(primaryDocument.lastIndexOf('/') + 1)
                    : primaryDocument;
            String xmlUrl = "https://www.sec.gov/Archives/edgar/data/" + cikNoLeadingZeros + "/" + accessionNoDashes
                    + "/" + basename;

            TransactionTally tally = fetchAndTally(xmlUrl);
            try {
                Thread.sleep(150);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (tally == null) {
                continue;
            }
            if (tally.buyShares() > 0) {
                buyShares += tally.buyShares();
                buyFilings.add(accession);
            }
            if (tally.sellShares() > 0) {
                sellShares += tally.sellShares();
                sellFilings.add(accession);
            }
        }

        if (buyFilings.isEmpty() && sellFilings.isEmpty()) {
            return new UsChipMetric(code, asOfDate, WINDOW_DAYS, 0L, 0L, 0L, 0, 0, fetchedAt);
        }
        return new UsChipMetric(code, asOfDate, WINDOW_DAYS, buyShares, sellShares, buyShares - sellShares,
                buyFilings.size(), sellFilings.size(), fetchedAt);
    }

    private TransactionTally fetchAndTally(String xmlUrl) {
        try {
            String xml = restClient.get().uri(xmlUrl).retrieve().body(String.class);
            Document doc = parseXml(xml);
            NodeList transactions = doc.getElementsByTagName("nonDerivativeTransaction");
            long buy = 0;
            long sell = 0;
            for (int i = 0; i < transactions.getLength(); i++) {
                Element tx = (Element) transactions.item(i);
                String code = textOf(tx, "transactionCode");
                double shares = parseDouble(textOf(tx, "transactionShares"));
                if ("P".equals(code)) {
                    buy += Math.round(shares);
                } else if ("S".equals(code)) {
                    sell += Math.round(shares);
                }
            }
            return new TransactionTally(buy, sell);
        } catch (Exception e) {
            log.warn("解析 Form 4 XML 失敗（{}）：{}", xmlUrl, e.getMessage());
            return null;
        }
    }

    /** XML 結構是巢狀的 <transactionCode><value>P</value></transactionCode>，取第一層底下第一個 value 節點文字。 */
    private String textOf(Element parent, String tagName) {
        NodeList nodes = parent.getElementsByTagName(tagName);
        if (nodes.getLength() == 0) {
            return null;
        }
        Element node = (Element) nodes.item(0);
        NodeList values = node.getElementsByTagName("value");
        if (values.getLength() == 0) {
            return node.getTextContent() == null ? null : node.getTextContent().trim();
        }
        return values.item(0).getTextContent().trim();
    }

    private double parseDouble(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        try {
            return Double.parseDouble(text.replace(",", "").trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private Document parseXml(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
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

    private record TransactionTally(long buyShares, long sellShares) {
    }
}
