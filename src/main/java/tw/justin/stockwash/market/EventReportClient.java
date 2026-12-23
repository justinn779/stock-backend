package tw.justin.stockwash.market;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 007 用的公司事件報表（除權息、減資、面額變更、ETF 分割）。只負責取得表格，欄位的意義由呼叫端依標題判斷。
 * 查無資料回傳空的清單；連不到或格式不對丟出 {@link SourceException}，不能把失敗當成「沒有事件」。
 */
@Component
public class EventReportClient {

    /** 表頭與資料列。 */
    public record Table(List<String> fields, List<List<String>> rows) {
    }

    /** 報表種類與兩個市場的路徑；ETF 分割只有上市。 */
    public enum Report {
        DIVIDEND("/rwd/zh/exRight/TWT49U", "/www/zh-tw/bulletin/exDailyQ"),
        CAPITAL_REDUCTION("/rwd/zh/reducation/TWTAUU", "/www/zh-tw/bulletin/revivt"),
        PAR_VALUE_CHANGE("/rwd/zh/change/TWTB8U", "/www/zh-tw/bulletin/pvChgRslt"),
        SPLIT("/rwd/zh/split/TWTCAU", null);

        private final String twsePath;
        private final String tpexPath;

        Report(String twsePath, String tpexPath) {
            this.twsePath = twsePath;
            this.tpexPath = tpexPath;
        }

        public boolean supports(Exchange exchange) {
            return exchange == Exchange.TWSE || tpexPath != null;
        }
    }

    private static final DateTimeFormatter COMPACT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter SLASHED = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final MarketHttpClient http;

    public EventReportClient(MarketHttpClient http) {
        this.http = http;
    }

    /** 期間兩端都含。補歷史時請一次一季，並放在 {@link MarketHttpClient#patiently} 裡。 */
    public List<Table> fetch(Report report, Exchange exchange, LocalDate from, LocalDate to) {
        if (!report.supports(exchange)) {
            return List.of();
        }
        MarketSource source = exchange == Exchange.TWSE ? MarketSource.TWSE_EVENT : MarketSource.TPEX_EVENT;
        byte[] body = exchange == Exchange.TWSE
                ? http.twse(source, report.twsePath + "?startDate=" + from.format(COMPACT) + "&endDate="
                        + to.format(COMPACT) + "&response=json")
                : http.tpex(source, report.tpexPath + "?startDate=" + from.format(SLASHED) + "&endDate="
                        + to.format(SLASHED) + "&response=json");
        return parse(source, body);
    }

    /**
     * 加權股價報酬指數（含股利）一個月份的日資料。{@code month} 取當月任一天。查無資料回傳空的清單。
     */
    public List<Table> totalReturnIndex(LocalDate month) {
        byte[] body = http.twse(MarketSource.TWSE_INDEX_TR,
                "/rwd/zh/TAIEX/MFI94U?date=" + month.withDayOfMonth(1).format(COMPACT) + "&response=json");
        return parse(MarketSource.TWSE_INDEX_TR, body);
    }

    /**
     * 證交所查無資料回 {@code {"stat":"很抱歉，沒有符合條件的資料!"}}；櫃買回 {@code stat: ok} 加上空的 {@code data}。
     * 兩種都已在 2026-12-22 實際確認。
     */
    public static List<Table> parse(MarketSource source, byte[] body) {
        ReportParser.Report report;
        try {
            report = ReportParser.parse(body, code -> true, row -> {
            });
        } catch (IOException | RuntimeException e) {
            throw new SourceException(source, SourceException.Kind.FAILED, "回應格式無法解析");
        }
        if (!report.stat().equalsIgnoreCase("ok")) {
            if (report.stat().contains("沒有符合") || report.stat().contains("查無資料")) {
                return List.of();
            }
            throw new SourceException(source, SourceException.Kind.FAILED, "來源回覆：" + report.stat());
        }
        List<Table> tables = new ArrayList<>();
        for (ReportParser.Table t : report.tables()) {
            if (!t.fields().isEmpty()) {
                tables.add(new Table(t.fields(), t.rows()));
            }
        }
        if (tables.isEmpty()) {
            throw new SourceException(source, SourceException.Kind.FAILED, "回應沒有表頭，來源可能改版");
        }
        return tables;
    }
}
