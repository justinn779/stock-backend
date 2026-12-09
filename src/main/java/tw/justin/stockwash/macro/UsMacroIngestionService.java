package tw.justin.stockwash.macro;

import java.io.BufferedReader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.persistence.UsMacroIndicator;
import tw.justin.stockwash.persistence.UsMacroIndicatorRepository;

/**
 * 美股總經指標。原本三項都抓 FRED 的 fredgraph.csv（免金鑰的 CSV 匯出端點），
 * 但這個端點對非瀏覽器的 HTTP client 會做連線層級的封鎖（建立連線後直接不回應，
 * 本機與 Render 都會卡住），改用三個不會被擋、也不需要金鑰的官方 API：
 *
 * 領先＝美國公債 10 年期與 3 個月殖利率利差（US Treasury 官方每日殖利率曲線 CSV，
 *       利差轉負即「殖利率曲線倒掛」，是美國最廣為人知的衰退領先指標）；
 * 同時＝OECD 美國工業生產指數（除營建業，季節調整後，2015=100，OECD KEI 資料庫）；
 * 落後＝OECD 美國失業率（季節調整後，占勞動力百分比，OECD KEI 資料庫）。
 *
 * 原本用的 OECD 綜合領先指標（CLI）序列本身在 2024-01 之後就不再更新，
 * 已經不適合當「領先指標」用，故改用公債利差。
 */
@Service
public class UsMacroIngestionService {

    private static final Logger log = LoggerFactory.getLogger(UsMacroIngestionService.class);
    private static final int MONTHS = 24;
    private static final DateTimeFormatter TREASURY_DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");

    private final RestClient restClient;
    private final UsMacroIndicatorRepository usMacroIndicatorRepository;

    public UsMacroIngestionService(UsMacroIndicatorRepository usMacroIndicatorRepository) {
        this.usMacroIndicatorRepository = usMacroIndicatorRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder()
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    public List<UsMacroIndicatorDto> ingestUsMacroIndicators() {
        Map<String, BigDecimal> leading = fetchYieldSpread();
        Map<String, BigDecimal> coincident = fetchOecdSeries(
                "https://sdmx.oecd.org/public/rest/data/OECD.SDD.STES,DSD_KEI@DF_KEI,4.0/USA.M.PRVM.IX.BTE.Y._Z");
        Map<String, BigDecimal> unemployment = fetchOecdSeries(
                "https://sdmx.oecd.org/public/rest/data/OECD.SDD.STES,DSD_KEI@DF_KEI,4.0/USA.M.UNEMP.PT_LF._T.Y._Z");

        List<String> months = new ArrayList<>(coincident.keySet());
        months.retainAll(unemployment.keySet());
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

    /** OECD SDMX 的 CSV（csvfilewithlabels）欄位順序不固定，但一定有 TIME_PERIOD 跟 OBS_VALUE 這兩個欄位名稱，照名稱找欄位索引。 */
    private Map<String, BigDecimal> fetchOecdSeries(String dataUrl) {
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        try {
            String csv = restClient.get()
                    .uri(dataUrl + "?format=csvfilewithlabels")
                    .retrieve()
                    .body(String.class);
            try (BufferedReader reader = new BufferedReader(new StringReader(csv))) {
                String headerLine = reader.readLine();
                if (headerLine == null) {
                    return result;
                }
                String[] headers = headerLine.split(",", -1);
                int timeIdx = indexOf(headers, "TIME_PERIOD");
                int valueIdx = indexOf(headers, "OBS_VALUE");
                if (timeIdx < 0 || valueIdx < 0) {
                    log.error("OECD 回應找不到 TIME_PERIOD/OBS_VALUE 欄位");
                    return result;
                }
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] cols = line.split(",", -1);
                    if (cols.length <= Math.max(timeIdx, valueIdx)) {
                        continue;
                    }
                    String time = cols[timeIdx].trim();
                    String valueText = cols[valueIdx].trim();
                    if (time.length() < 7 || valueText.isEmpty()) {
                        continue;
                    }
                    String yearMonth = time.substring(0, 7).replace("-", "");
                    try {
                        result.put(yearMonth, new BigDecimal(valueText));
                    } catch (NumberFormatException ignored) {
                        // 跳過無法解析的列
                    }
                }
            }
        } catch (Exception e) {
            log.error("抓取 OECD 序列失敗（{}）：{}", dataUrl, e.getMessage());
        }
        return result;
    }

    /** 10 年期減 3 個月公債殖利率，按月平均（Treasury 只能按年份下載，近 24 個月涵蓋最多 3 個日曆年）。 */
    private Map<String, BigDecimal> fetchYieldSpread() {
        Map<String, List<BigDecimal>> dailySpreadsByMonth = new LinkedHashMap<>();
        int currentYear = LocalDate.now().getYear();
        for (int year = currentYear - 2; year <= currentYear; year++) {
            try {
                String csv = restClient.get()
                        .uri("https://home.treasury.gov/resource-center/data-chart-center/interest-rates/daily-treasury-rates.csv/{year}/all?type=daily_treasury_yield_curve&field_tdr_date_value={year2}&page&_format=csv",
                                Map.of("year", year, "year2", year))
                        .retrieve()
                        .body(String.class);
                accumulateYieldSpreads(csv, dailySpreadsByMonth);
            } catch (Exception e) {
                log.error("抓取美國公債殖利率曲線（{}年）失敗：{}", year, e.getMessage());
            }
        }

        Map<String, BigDecimal> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<BigDecimal>> entry : dailySpreadsByMonth.entrySet()) {
            List<BigDecimal> values = entry.getValue();
            BigDecimal sum = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            result.put(entry.getKey(), sum.divide(BigDecimal.valueOf(values.size()), 4, RoundingMode.HALF_UP));
        }
        return result;
    }

    private void accumulateYieldSpreads(String csv, Map<String, List<BigDecimal>> dailySpreadsByMonth) {
        try (BufferedReader reader = new BufferedReader(new StringReader(csv))) {
            String headerLine = reader.readLine();
            if (headerLine == null) {
                return;
            }
            String[] headers = headerLine.split(",", -1);
            int tenYearIdx = indexOfStripped(headers, "10 Yr");
            int threeMonthIdx = indexOfStripped(headers, "3 Mo");
            if (tenYearIdx < 0 || threeMonthIdx < 0) {
                log.error("Treasury 殖利率曲線 CSV 找不到 10 Yr / 3 Mo 欄位");
                return;
            }
            String line;
            while ((line = reader.readLine()) != null) {
                String[] cols = line.split(",", -1);
                if (cols.length <= Math.max(tenYearIdx, threeMonthIdx)) {
                    continue;
                }
                try {
                    LocalDate date = LocalDate.parse(cols[0].trim(), TREASURY_DATE);
                    BigDecimal tenYear = new BigDecimal(cols[tenYearIdx].trim());
                    BigDecimal threeMonth = new BigDecimal(cols[threeMonthIdx].trim());
                    String yearMonth = String.format("%04d%02d", date.getYear(), date.getMonthValue());
                    dailySpreadsByMonth.computeIfAbsent(yearMonth, k -> new ArrayList<>())
                            .add(tenYear.subtract(threeMonth));
                } catch (Exception ignored) {
                    // 跳過無法解析的列（例如缺值或日期格式異常）
                }
            }
        } catch (Exception e) {
            log.error("解析 Treasury 殖利率曲線 CSV 失敗：{}", e.getMessage());
        }
    }

    private static int indexOf(String[] headers, String name) {
        for (int i = 0; i < headers.length; i++) {
            if (headers[i].trim().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfStripped(String[] headers, String name) {
        for (int i = 0; i < headers.length; i++) {
            String stripped = headers[i].trim().replace("\"", "");
            if (stripped.equals(name)) {
                return i;
            }
        }
        return -1;
    }
}
