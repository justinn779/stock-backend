package tw.justin.stockwash.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.config.AlpacaProperties;
import tw.justin.stockwash.config.FugleProperties;
import tw.justin.stockwash.config.SourceProperties;
import tw.justin.stockwash.config.TwMisProperties;

/** 四個來源各取哪個欄位。MIS、Yahoo 的格式取自 2026-12-21 的實際回應，富果、Alpaca 取自官方文件。 */
class QuoteFeedTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private String url;
    private int status = 200;
    private String body = "{}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.add(URLDecoder.decode(exchange.getRequestURI().toString(), StandardCharsets.UTF_8));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static Deadline plenty() {
        return Deadline.in(Duration.ofSeconds(40));
    }

    private static List<String> codes(int count) {
        return IntStream.range(0, count).mapToObj(i -> String.valueOf(1000 + i)).toList();
    }

    // ---------------------------------------------------------------- MIS ----

    private MisQuoteFeed mis() {
        TwMisProperties properties = new TwMisProperties();
        properties.setBaseUrl(url + "/mis");
        return new MisQuoteFeed(properties);
    }

    private SourceQuote misRow(String fields) {
        body = "{\"msgArray\":[{\"c\":\"\",\"z\":\"-\"},{\"c\":\"1203\",\"d\":\"20261221\",\"t\":\"13:30:00\","
                + "\"y\":\"38.8500\"," + fields + "}]}";
        return mis().fetch(List.of("1203"), plenty()).get("1203");
    }

    /** z 是「-」時，trade 裡仍有最近成交。以前這裡填的是昨收 38.85。 */
    @Test
    void misUsesLastTradeWhenZIsDash() {
        SourceQuote quote = misRow("\"v\":\"34\",\"z\":\"-\",\"trade\":{\"t\":\"13:05:00\",\"z\":\"41.3500\"}");

        assertThat(quote.price()).isEqualByComparingTo("41.35");
        assertThat(quote.tradeTime()).isEqualTo(Instant.parse("2026-12-21T05:05:00Z"));
        assertThat(quote.reference()).isEqualByComparingTo("38.85");
        assertThat(quote.referenceDate()).isEqualTo(MONDAY);
        assertThat(requests.get(0)).contains("tse_1203.tw|otc_1203.tw");
    }

    @Test
    void misWithoutTradeHasNoPrice() {
        assertThat(misRow("\"v\":\"34\",\"z\":\"-\"").price()).isNull();
        assertThat(misRow("\"v\":\"34\",\"z\":\"-\",\"trade\":{\"t\":\"13:05:00\",\"z\":\"-\"}").price()).isNull();
        // 今天還沒有成交量：trade 沒有日期，可能是昨天的
        SourceQuote untraded = misRow("\"v\":\"0\",\"z\":\"-\",\"trade\":{\"t\":\"08:00:00\",\"z\":\"41\"}");
        assertThat(untraded.price()).isNull();
        assertThat(untraded.reference()).isEqualByComparingTo("38.85");
    }

    @Test
    void misUsesZOnlyWhenTradeIsMissing() {
        SourceQuote quote = misRow("\"v\":\"34\",\"z\":\"41.0000\"");
        assertThat(quote.price()).isEqualByComparingTo("41");
        assertThat(quote.tradeTime()).isEqualTo(Instant.parse("2026-12-21T05:30:00Z"));
    }

    @Test
    void misAsksForAtMostFiftyStocksPerRequest() {
        body = "{\"msgArray\":[]}";
        mis().fetch(codes(51), plenty());
        assertThat(requests).hasSize(2);
    }

    // ---------------------------------------------------------------- 富果 ----

    private FugleQuoteFeed fugle() {
        FugleProperties properties = new FugleProperties();
        properties.setBaseUrl(url + "/fugle");
        properties.setApiKey("test");
        return new FugleQuoteFeed(properties);
    }

    @Test
    void fugleIgnoresTrialPriceAndPreviousClose() {
        body = """
                {"date":"2026-12-21","symbol":"00713","referencePrice":57.85,"previousClose":59.1,"lastPrice":99,
                "closePrice":58,"closeTime":1797830400000000,
                "lastTrade":{"price":58.2,"time":1797831000000000},"lastTrial":{"price":99}}""";
        SourceQuote quote = fugle().fetch(List.of("00713"), plenty()).get("00713");

        assertThat(quote.price()).isEqualByComparingTo("58.2");
        assertThat(quote.tradeTime()).isEqualTo(Instant.ofEpochSecond(1797831000L));
        assertThat(quote.reference()).isEqualByComparingTo("57.85");
        assertThat(quote.referenceDate()).isEqualTo(MONDAY);
    }

    @Test
    void fugleFallsBackToClosePrice() {
        body = "{\"date\":\"2026-12-21\",\"lastPrice\":99,\"closePrice\":58,\"closeTime\":1797830400000000}";
        assertThat(fugle().fetch(List.of("1101"), plenty()).get("1101").price()).isEqualByComparingTo("58");
        body = "{\"date\":\"2026-12-21\",\"lastPrice\":99,\"referencePrice\":58}";
        assertThat(fugle().fetch(List.of("1101"), plenty()).get("1101").price()).isNull();
    }

    /** 免費方案每分鐘 60 次，程式只用 50 次，下一輪也一起算。 */
    @Test
    void fugleSendsAtMostFiftyRequestsPerMinute() {
        body = "{\"date\":\"2026-12-21\",\"closePrice\":58,\"closeTime\":1797830400000000}";
        FugleQuoteFeed feed = fugle();
        assertThat(feed.fetch(codes(60), plenty())).hasSize(50);
        assertThat(feed.fetch(codes(60), plenty())).isEmpty();
        assertThat(requests).hasSize(50);
    }

    @Test
    void fugleStopsWhenKeyIsRejectedOrServerIsDown() {
        status = 403;
        assertThat(fugle().fetch(codes(5), plenty())).isEmpty();
        assertThat(requests).hasSize(1);
        requests.clear();
        status = 500;
        assertThat(fugle().fetch(codes(5), plenty())).isEmpty();
        assertThat(requests).hasSize(2);
        requests.clear();
        status = 404; // 只是沒有這一檔，其他的要繼續
        fugle().fetch(codes(5), plenty());
        assertThat(requests).hasSize(5);
    }

    @Test
    void noRequestIsSentWithoutKeyOrTime() {
        assertThat(new FugleQuoteFeed(new FugleProperties()).fetch(codes(1), plenty())).isEmpty();
        assertThat(new AlpacaQuoteFeed(new AlpacaProperties()).fetch(codes(1), plenty())).isEmpty();
        assertThat(fugle().fetch(codes(1), Deadline.in(Duration.ofSeconds(7)))).isEmpty();
        assertThat(requests).isEmpty();
    }

    // ---------------------------------------------------------------- 美股 ----

    private SourceQuote yahoo(String meta) {
        body = "{\"chart\":{\"result\":[{\"meta\":{" + meta + "}}]}}";
        SourceProperties sources = new SourceProperties(null, null, null, url + "/yahoo", null, null, null, null,
                null, List.of(), List.of());
        return new YahooQuoteFeed(sources).fetch(List.of("AAPL"), plenty()).get("AAPL");
    }

    @Test
    void yahooUsesRegularMarketPrice() {
        SourceQuote quote = yahoo("\"regularMarketPrice\":337.76,\"regularMarketTime\":1797627600,"
                + "\"previousClose\":328.73,\"tradingPeriods\":[[{\"start\":1797604200}]]");

        assertThat(quote.price()).isEqualByComparingTo("337.76");
        assertThat(quote.tradeTime()).isEqualTo(Instant.parse("2026-12-18T21:00:00Z"));
        assertThat(quote.reference()).isEqualByComparingTo("328.73");
        assertThat(quote.referenceDate()).isEqualTo(LocalDate.of(2026, 12, 18));
        assertThat(requests.get(0)).isEqualTo("/yahoo/v8/finance/chart/AAPL");
    }

    /** 圖表已經換到新的一天，previousClose 就是最近成交那天的收盤，不能當那天的基準。 */
    @Test
    void yahooReferenceBelongsToTheChartedDay() {
        SourceQuote quote = yahoo("\"regularMarketPrice\":337.76,\"regularMarketTime\":1797627600,"
                + "\"previousClose\":337.76,\"tradingPeriods\":[[{\"start\":1797863400}]]");
        assertThat(quote.referenceDate()).isEqualTo(MONDAY);
    }

    private Map<String, SourceQuote> alpaca(String json) {
        body = json;
        AlpacaProperties properties = new AlpacaProperties();
        properties.setBaseUrl(url + "/alpaca");
        properties.setApiKeyId("test");
        properties.setApiSecretKey("test");
        return new AlpacaQuoteFeed(properties).fetch(List.of("AAPL", "MSFT"), plenty());
    }

    /** 買價是 0 也不影響，只看成交價；成交價是 0 就是沒有資料。 */
    @Test
    void alpacaUsesTradeInsteadOfBidAndAsk() {
        Map<String, SourceQuote> quotes = alpaca("""
                {"AAPL":{"latestQuote":{"ap":321.54,"bp":0},"prevDailyBar":{"c":300},
                "latestTrade":{"p":337.7,"t":"2026-12-18T20:59:59.123456789Z"}},
                "MSFT":{"latestTrade":{"p":0,"t":"2026-12-18T20:59:59Z"}}}""");

        assertThat(quotes.get("AAPL").price()).isEqualByComparingTo("337.7");
        assertThat(quotes.get("AAPL").reference()).isNull();
        assertThat(quotes.get("MSFT").price()).isNull();
        assertThat(requests).hasSize(1);
        assertThat(alpaca("{\"AAPL\":{\"latestQuote\":{\"ap\":321.54,\"bp\":0}}}")).isEmpty();
    }

    /** 只採用紐約時間 09:30～16:00 的成交；12 月是冬令（UTC-5），7 月是夏令（UTC-4）。 */
    @Test
    void alpacaUsesRegularSessionTradesOnly() {
        Map<String, Boolean> cases = new java.util.LinkedHashMap<>();
        cases.put("2026-12-18T14:29:59Z", false); // 冬令 09:29:59，盤前
        cases.put("2026-12-18T14:30:00Z", true); // 冬令 09:30
        cases.put("2026-12-18T21:00:00.500Z", true); // 冬令 16:00:00.5，收盤那一秒
        cases.put("2026-12-18T21:51:19Z", false); // 冬令 16:51，盤後（12-22 實際看到的 NVDA）
        cases.put("2026-07-17T13:29:00Z", false); // 夏令 09:29，盤前
        cases.put("2026-07-17T13:30:00Z", true); // 夏令 09:30
        cases.put("2026-07-17T20:00:00Z", true); // 夏令 16:00
        cases.put("2026-07-17T20:05:00Z", false); // 夏令 16:05，盤後
        cases.put("2026-12-19T15:00:00Z", false); // 週六
        cases.forEach((time, regular) -> {
            requests.clear();
            SourceQuote quote = alpaca("{\"AAPL\":{\"latestTrade\":{\"p\":337.7,\"t\":\"" + time + "\"}}}")
                    .get("AAPL");
            assertThat(quote.hasTrade()).as(time).isEqualTo(regular);
            assertThat(quote.tradeTime()).as(time).isEqualTo(regular ? Instant.parse(time) : null);
        });
    }

    @Test
    void wholeSourceFailureIsReported() {
        status = 500;
        assertThatThrownBy(() -> mis().fetch(codes(1), plenty())).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> alpaca("{}")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void zeroAndNegativePricesAreNoData() {
        for (String price : List.of("0", "-1")) {
            assertThat(new SourceQuote("X", QuoteOrigin.YAHOO, new BigDecimal(price), Instant.EPOCH, null, null)
                    .hasTrade()).isFalse();
        }
    }
}
