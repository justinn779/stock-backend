package tw.justin.stockwash.macro;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.SourceProperties;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.MacroIndicatorRepository;

/**
 * 抓取台灣總經月資料：國發會「景氣指標及燈號」資料集（政府資料開放平台 dataset 6099）。
 * 下載連結透過 data.gov.tw 的 dataset API 動態取得，避免政府那邊換檔案後網址失效。
 */
@Service
public class MacroIngestionService {

    private static final Logger log = LoggerFactory.getLogger(MacroIngestionService.class);
    private static final String CSV_ENTRY_NAME = "景氣指標與燈號.csv";

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MacroIndicatorRepository macroIndicatorRepository;
    private final TransactionTemplate transaction;
    private final String datasetUrl;

    public MacroIngestionService(MacroIndicatorRepository macroIndicatorRepository, TransactionTemplate transaction,
            SourceProperties sources) {
        this.transaction = transaction;
        this.datasetUrl = sources.macroDatasetUrl();
        this.macroIndicatorRepository = macroIndicatorRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder()
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    public List<MacroIndicatorDto> ingestMacroIndicators() {
        try {
            return refresh();
        } catch (Exception e) {
            log.error("抓取景氣指標資料失敗：{}", e.getMessage());
            return List.of();
        }
    }

    /** 失敗時丟出例外，並保留原本的資料。 */
    public List<MacroIndicatorDto> refresh() throws Exception {
        String downloadUrl = fetchDownloadUrl();
        if (downloadUrl == null) {
            throw new IllegalStateException("找不到景氣指標資料集的下載連結");
        }
        log.info("景氣指標下載連結：{}", downloadUrl);
        byte[] zipBytes = restClient.get().uri(java.net.URI.create(downloadUrl)).retrieve().body(byte[].class);
        List<MacroIndicator> parsed = parseZip(zipBytes);
        if (parsed.isEmpty()) {
            throw new IllegalStateException("景氣指標檔案裡沒有資料");
        }
        List<MacroIndicator> saved = transaction.execute(tx -> {
            macroIndicatorRepository.deleteAllInBatch();
            return macroIndicatorRepository.saveAll(parsed);
        });
        log.info("景氣指標資料更新完成，共 {} 筆", saved.size());
        return saved.stream()
                .sorted((a, b) -> b.getYearMonth().compareTo(a.getYearMonth()))
                .map(MacroIndicatorDto::from)
                .toList();
    }

    private String fetchDownloadUrl() {
        String body = restClient.get()
                .uri(datasetUrl)
                .header("Accept", "application/json, text/plain, */*")
                .retrieve()
                .body(String.class);
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode distribution = root.path("result").path("distribution");
            if (distribution.isArray() && distribution.size() > 0) {
                return distribution.get(0).path("resourceDownloadUrl").asText(null);
            }
            return null;
        } catch (Exception e) {
            log.error("解析景氣指標 dataset API 回應失敗：{}", e.getMessage());
            return null;
        }
    }

    private List<MacroIndicator> parseZip(byte[] zipBytes) throws Exception {
        List<MacroIndicator> result = new ArrayList<>();
        Instant fetchedAt = Instant.now();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.getName().equals(CSV_ENTRY_NAME)) {
                    continue;
                }
                BufferedReader reader = new BufferedReader(new InputStreamReader(zis, StandardCharsets.UTF_8));
                String header = reader.readLine(); // 跳過標頭列
                if (header == null) {
                    break;
                }
                String line;
                while ((line = reader.readLine()) != null) {
                    MacroIndicator row = parseLine(line, fetchedAt);
                    if (row != null) {
                        result.add(row);
                    }
                }
                break;
            }
        }
        return result;
    }

    private MacroIndicator parseLine(String line, Instant fetchedAt) {
        if (line == null || line.isBlank()) {
            return null;
        }
        String[] cols = line.split(",", -1);
        if (cols.length < 9) {
            return null;
        }
        String yearMonth = unquote(cols[0]);
        BigDecimal leadingIndex = parseDecimal(unquote(cols[1]));
        BigDecimal coincidentIndex = parseDecimal(unquote(cols[3]));
        BigDecimal laggingIndex = parseDecimal(unquote(cols[5]));
        Integer signalScore = parseInt(unquote(cols[7]));
        String signalLight = unquote(cols[8]);
        if (yearMonth == null || yearMonth.isBlank()) {
            return null;
        }
        return new MacroIndicator(yearMonth, leadingIndex, coincidentIndex, laggingIndex, signalScore,
                signalLight.isBlank() ? null : signalLight, fetchedAt);
    }

    private String unquote(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private BigDecimal parseDecimal(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer parseInt(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
