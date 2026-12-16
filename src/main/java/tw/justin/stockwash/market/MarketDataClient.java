package tw.justin.stockwash.market;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/**
 * 依指定日期取得全市場資料。每份回應都會核對日期和欄位名稱，
 * 來源改版或回覆別天的資料時直接失敗，不會把錯的資料存進去。
 */
@Component
public class MarketDataClient {

    private static final DateTimeFormatter COMPACT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter SLASHED = DateTimeFormatter.ofPattern("yyyy/MM/dd");
    private static final Consumer<List<String>> IGNORE = row -> {
    };

    /** 用到的欄位位置與名稱。上櫃法人的名稱重複，只能靠位置。 */
    private static final Map<MarketSource, Map<Integer, String>> HEADERS = Map.of(
            MarketSource.TWSE_PRICE, Map.of(0, "證券代號", 2, "成交股數", 4, "成交金額", 5, "開盤價", 6, "最高價",
                    7, "最低價", 8, "收盤價"),
            MarketSource.TPEX_PRICE, Map.of(0, "代號", 2, "收盤", 4, "開盤", 5, "最高", 6, "最低", 8, "成交股數",
                    9, "成交金額(元)"),
            MarketSource.TWSE_INSTITUTIONAL, Map.of(0, "證券代號", 4, "外陸資買賣超股數(不含外資自營商)",
                    10, "投信買賣超股數", 11, "自營商買賣超股數", 18, "三大法人買賣超股數"),
            MarketSource.TPEX_INSTITUTIONAL, Map.of(0, "代號", 4, "買賣超股數", 13, "買賣超股數", 22, "買賣超股數",
                    23, "三大法人買賣超股數合計"),
            MarketSource.TWSE_MARGIN, Map.of(0, "代號", 5, "前日餘額", 6, "今日餘額", 11, "前日餘額", 12, "今日餘額"),
            MarketSource.TPEX_MARGIN, Map.of(0, "代號", 2, "前資餘額(張)", 6, "資餘額", 10, "前券餘額(張)", 14, "券餘額"),
            MarketSource.TWSE_VALUATION, Map.of(0, "證券代號", 3, "殖利率(%)", 5, "本益比", 6, "股價淨值比"),
            MarketSource.TPEX_VALUATION, Map.of(0, "股票代號", 2, "本益比", 5, "殖利率(%)", 6, "股價淨值比"));

    private final MarketHttpClient http;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MarketDataClient(MarketHttpClient http) {
        this.http = http;
    }

    public List<MarketRows.Price> prices(Exchange exchange, LocalDate date, Predicate<String> keep) {
        MarketSource source = MarketSource.price(exchange);
        byte[] body = exchange == Exchange.TWSE
                ? http.twse(source, "/rwd/zh/afterTrading/MI_INDEX?date=" + date.format(COMPACT)
                        + "&type=ALLBUT0999&response=json")
                : http.tpex(source, "/www/zh-tw/afterTrading/dailyQuotes?date=" + date.format(SLASHED)
                        + "&type=EW&response=json");
        return rows(source, date, body, keep, IGNORE).stream().map(r -> exchange == Exchange.TWSE
                ? new MarketRows.Price(r.get(0), r.get(1), decimal(r.get(5)), decimal(r.get(6)), decimal(r.get(7)),
                        decimal(r.get(8)), integer(r.get(2)), integer(r.get(4)))
                : new MarketRows.Price(r.get(0), r.get(1), decimal(r.get(4)), decimal(r.get(5)), decimal(r.get(6)),
                        decimal(r.get(2)), integer(r.get(8)), integer(r.get(9))))
                .toList();
    }

    /** @param everyRow 每一列都會呼叫，包含 ETF、權證等沒有保留的列 */
    public List<MarketRows.Institutional> institutional(Exchange exchange, LocalDate date, Predicate<String> keep,
            Consumer<MarketRows.Institutional> everyRow) {
        MarketSource source = MarketSource.institutional(exchange);
        byte[] body = exchange == Exchange.TWSE
                ? http.twse(source, "/rwd/zh/fund/T86?date=" + date.format(COMPACT) + "&selectType=ALL&response=json")
                : http.tpex(source, "/www/zh-tw/insti/dailyTrade?type=Daily&sect=EW&date=" + date.format(SLASHED)
                        + "&response=json");
        return rows(source, date, body, keep, row -> everyRow.accept(toInstitutional(exchange, row))).stream()
                .map(row -> toInstitutional(exchange, row)).toList();
    }

    private static MarketRows.Institutional toInstitutional(Exchange exchange, List<String> r) {
        return exchange == Exchange.TWSE
                ? new MarketRows.Institutional(r.get(0), orZero(r, 4), orZero(r, 10), orZero(r, 11), orZero(r, 18))
                : new MarketRows.Institutional(r.get(0), orZero(r, 4), orZero(r, 13), orZero(r, 22), orZero(r, 23));
    }

    public List<MarketRows.Margin> margin(Exchange exchange, LocalDate date, Predicate<String> keep,
            Consumer<MarketRows.Margin> everyRow) {
        MarketSource source = MarketSource.margin(exchange);
        byte[] body = exchange == Exchange.TWSE
                ? http.twse(source, "/rwd/zh/marginTrading/MI_MARGN?date=" + date.format(COMPACT)
                        + "&selectType=ALL&response=json")
                : http.tpex(source, "/www/zh-tw/margin/balance?date=" + date.format(SLASHED) + "&response=json");
        return rows(source, date, body, keep, row -> {
            if (row.size() > 14) { // 上市的第一張表是全市場統計，欄位較少
                everyRow.accept(toMargin(exchange, row));
            }
        }).stream().map(row -> toMargin(exchange, row)).toList();
    }

    private static MarketRows.Margin toMargin(Exchange exchange, List<String> r) {
        boolean twse = exchange == Exchange.TWSE;
        Long margin = integer(r.get(6));
        Long previousMargin = integer(r.get(twse ? 5 : 2));
        Long shortSale = integer(r.get(twse ? 12 : 14));
        Long previousShortSale = integer(r.get(twse ? 11 : 10));
        return new MarketRows.Margin(r.get(0), margin, difference(margin, previousMargin), shortSale,
                difference(shortSale, previousShortSale));
    }

    public List<MarketRows.Valuation> valuations(Exchange exchange, LocalDate date, Predicate<String> keep) {
        MarketSource source = MarketSource.valuation(exchange);
        byte[] body = exchange == Exchange.TWSE
                ? http.twse(source, "/rwd/zh/afterTrading/BWIBBU_d?date=" + date.format(COMPACT)
                        + "&selectType=ALL&response=json")
                : http.tpex(source, "/www/zh-tw/afterTrading/peQryDate?date=" + date.format(SLASHED)
                        + "&response=json");
        return rows(source, date, body, keep, IGNORE).stream().map(r -> exchange == Exchange.TWSE
                ? new MarketRows.Valuation(r.get(0), decimal(r.get(5)), decimal(r.get(3)), decimal(r.get(6)))
                : new MarketRows.Valuation(r.get(0), decimal(r.get(2)), decimal(r.get(5)), decimal(r.get(6))))
                .toList();
    }

    /** 月營收沒有指定日期的端點，只有目前最新的月份。 */
    public List<MarketRows.Revenue> revenues(Exchange exchange, Predicate<String> keep) {
        MarketSource source = MarketSource.revenue(exchange);
        byte[] body = exchange == Exchange.TWSE
                ? http.twseOpenapi(source, "/v1/opendata/t187ap05_L")
                : http.tpex(source, "/openapi/v1/mopsfin_t187ap05_O");
        List<MarketRows.Revenue> result = new ArrayList<>();
        try {
            for (JsonNode row : objectMapper.readTree(body)) {
                String code = row.path("公司代號").asText().strip();
                if (keep.test(code) && row.has("營業收入-去年同月增減(%)")) {
                    result.add(new MarketRows.Revenue(code, row.path("資料年月").asText().strip(),
                            integer(row.path("營業收入-當月營收").asText()),
                            decimal(row.path("營業收入-上月比較增減(%)").asText()),
                            decimal(row.path("營業收入-去年同月增減(%)").asText())));
                }
            }
        } catch (IOException e) {
            throw new SourceException(source, SourceException.Kind.FAILED, "回應不是 JSON");
        }
        if (result.isEmpty()) {
            throw new SourceException(source, SourceException.Kind.NO_DATA, "沒有任何公司的月營收");
        }
        return result;
    }

    private static List<List<String>> rows(MarketSource source, LocalDate date, byte[] body, Predicate<String> keep,
            Consumer<List<String>> everyRow) {
        ReportParser.Report report;
        try {
            int[] seen = { 0 };
            report = ReportParser.parse(body, keep, row -> {
                seen[0]++;
                everyRow.accept(row);
            });
            if (!report.stat().equalsIgnoreCase("ok")) {
                boolean noData = report.stat().contains("沒有符合") || report.stat().contains("查無資料");
                throw new SourceException(source,
                        noData ? SourceException.Kind.NO_DATA : SourceException.Kind.FAILED,
                        "來源回覆：" + report.stat());
            }
            if (!report.date().equals(date.format(COMPACT))) {
                throw new SourceException(source, SourceException.Kind.FAILED,
                        "要求 " + date + "，來源回覆的日期是 " + report.date());
            }
            if (seen[0] == 0) {
                throw new SourceException(source, SourceException.Kind.NO_DATA, date + " 沒有資料");
            }
        } catch (IOException | IndexOutOfBoundsException e) {
            throw new SourceException(source, SourceException.Kind.FAILED, "回應格式無法解析");
        }
        List<List<String>> result = new ArrayList<>();
        boolean found = false;
        for (ReportParser.Table table : report.tables()) {
            if (matches(table.fields(), HEADERS.get(source))) {
                found = true;
                result.addAll(table.rows());
            }
        }
        if (!found) {
            throw new SourceException(source, SourceException.Kind.FAILED, "找不到預期的欄位，來源可能改版");
        }
        int columns = HEADERS.get(source).keySet().stream().mapToInt(Integer::intValue).max().orElseThrow();
        if (result.stream().anyMatch(row -> row.size() <= columns)) {
            throw new SourceException(source, SourceException.Kind.FAILED, "資料列的欄位數不足");
        }
        return result;
    }

    private static boolean matches(List<String> fields, Map<Integer, String> expected) {
        return expected.entrySet().stream().allMatch(e -> e.getKey() < fields.size()
                && fields.get(e.getKey()).replaceAll("\\s", "").equals(e.getValue()));
    }

    static BigDecimal decimal(String text) {
        try {
            return new BigDecimal(text.replace(",", "").strip());
        } catch (NumberFormatException e) {
            return null; // --、---、N/A、空白都代表沒有值
        }
    }

    static Long integer(String text) {
        BigDecimal value = decimal(text);
        return value == null ? null : value.longValue();
    }

    private static long orZero(List<String> row, int index) {
        Long value = integer(row.get(index));
        return value == null ? 0 : value;
    }

    private static Long difference(Long today, Long previous) {
        return today == null || previous == null ? null : today - previous;
    }
}
