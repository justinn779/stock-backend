package tw.justin.stockwash.smartorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.quote.AlpacaQuoteFeed;
import tw.justin.stockwash.quote.FugleQuoteFeed;
import tw.justin.stockwash.quote.MisQuoteFeed;
import tw.justin.stockwash.quote.QuoteFeed;
import tw.justin.stockwash.quote.QuoteOrigin;
import tw.justin.stockwash.quote.QuoteService;
import tw.justin.stockwash.quote.SourceQuote;
import tw.justin.stockwash.quote.YahooQuoteFeed;
import tw.justin.stockwash.schedule.MarketCalendar;
import tw.justin.stockwash.schedule.MarketHoursService;
import tw.justin.stockwash.smartorder.RuleCheckStore.Check;
import tw.justin.stockwash.smartorder.RuleCheckStore.Result;
import tw.justin.stockwash.smartorder.RuleCheckStore.Stage;

/** 006：依市場的收盤判斷與盤中檢查、休市日、自己抓報價、喚醒、最後一次檢查、中文通知。只有來源、Telegram 和時鐘是假的。 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:alerts;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
@AutoConfigureMockMvc
class AlertFlowTest {

    private static final LocalDate FRIDAY = LocalDate.of(2026, 12, 18);
    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);

    @MockitoBean
    private FugleQuoteFeed fugle;
    @MockitoBean
    private MisQuoteFeed mis;
    @MockitoBean
    private YahooQuoteFeed yahoo;
    @MockitoBean
    private AlpacaQuoteFeed alpaca;
    @MockitoBean
    private TelegramNotifierService telegram;
    @MockitoBean
    private Clock clock;
    /** 008 的背景補歷史會連到真的證交所，這裡換掉；行為另外在 RuleSymbolFlowTest 測。 */
    @MockitoBean
    private RuleHistoryBackfill history;

    @Autowired
    private QuoteService quotes;
    @Autowired
    private SmartOrderSchedulerService smartOrders;
    @Autowired
    private RuleCheckStore checks;
    @Autowired
    private MarketHoursService hours;
    @Autowired
    private MarketCalendar calendar;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mvc;

    private final AtomicLong elapsedSeconds = new AtomicLong();
    private final Map<QuoteOrigin, Map<String, SourceQuote>> replies = new HashMap<>();

    @BeforeEach
    void setUp() {
        for (String table : List.of("clean_quotes", "raw_quotes", "price_history", "smart_order_trigger_log",
                "smart_order_rule", "tracked_symbol")) {
            jdbc.update("DELETE FROM " + table);
        }
        doReturn(ClockConfig.TAIPEI).when(clock).getZone();
        respond(fugle, QuoteOrigin.FUGLE);
        respond(mis, QuoteOrigin.TWSE_MIS);
        respond(yahoo, QuoteOrigin.YAHOO);
        respond(alpaca, QuoteOrigin.ALPACA);
        doReturn(true).when(telegram).notifyAll(anyString());
        ReflectionTestUtils.setField(smartOrders, "schedulerEnabled", true);
        calendar.reload();
        now("2026-12-21T10:00");
        restart();
    }

    @AfterEach
    void tearDown() {
        smartOrders.awaitIdle();
        ReflectionTestUtils.invokeMethod(quotes, "awaitIdle");
        ReflectionTestUtils.setField(smartOrders, "schedulerEnabled", false);
    }

    // ---------------------------------------------------------------- 工具 ----

    private void respond(QuoteFeed feed, QuoteOrigin origin) {
        replies.computeIfAbsent(origin, o -> new HashMap<>());
        doReturn(origin).when(feed).origin();
        doAnswer(call -> new HashMap<>(replies.get(origin))).when(feed).fetch(anyList(), any());
    }

    private void fail(QuoteFeed... feeds) {
        for (QuoteFeed feed : feeds) {
            doThrow(new IllegalStateException("down")).when(feed).fetch(anyList(), any());
        }
    }

    /** 等於重新啟動：報價和最後檢查都從資料庫重新載入。 */
    private void restart() {
        ReflectionTestUtils.invokeMethod(quotes, "awaitIdle");
        LongSupplier elapsed = () -> TimeUnit.SECONDS.toNanos(elapsedSeconds.get());
        ReflectionTestUtils.invokeMethod(quotes, "restart", elapsed);
        smartOrders.restart(elapsed);
        checks.restart();
    }

    private void now(String taipei) {
        doReturn(LocalDateTime.parse(taipei).atZone(ClockConfig.TAIPEI).toInstant()).when(clock).instant();
    }

    private static Instant taipei(String time) {
        return LocalDateTime.parse(time).atZone(ClockConfig.TAIPEI).toInstant();
    }

    private static Instant newYork(String time) {
        return LocalDateTime.parse(time).atZone(MarketHoursService.NEW_YORK).toInstant();
    }

    private void reply(QuoteOrigin origin, String code, String price, Instant tradeTime, String reference,
            LocalDate referenceDate) {
        replies.get(origin).put(code, new SourceQuote(code, origin, new BigDecimal(price), tradeTime,
                reference == null ? null : new BigDecimal(reference), referenceDate));
    }

    /** 過 60 秒再做一次盤中檢查（含抓報價）。 */
    private void intraday() {
        elapsedSeconds.addAndGet(60);
        smartOrders.runIntraday();
    }

    private long rule(String market, String code, String eod, String intraday, int max) {
        jdbc.update("""
                INSERT INTO smart_order_rule (name, scope, market, code, eod_conditions_json,
                intraday_conditions_json, max_notifications_per_day, created_at, updated_at)
                VALUES ('測試', ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)""",
                code == null ? "MARKET" : "STOCK", market, code, eod, intraday, max);
        return jdbc.queryForObject("SELECT MAX(id) FROM smart_order_rule", Long.class);
    }

    private static String price(String operator, String value) {
        return "[{\"indicatorKey\":\"PRICE_LAST\",\"operator\":\"" + operator + "\",\"value\":\"" + value + "\"}]";
    }

    private LocalDate armedDate(long id) {
        return jdbc.queryForObject("SELECT armed_date FROM smart_order_rule WHERE id = ?", LocalDate.class, id);
    }

    private List<String> messages(int count) {
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(telegram, times(count)).notifyAll(text.capture());
        return text.getAllValues();
    }

    private List<String> log() {
        return jdbc.queryForList("SELECT notify_status || ':' || COALESCE(error_message, '')"
                + " FROM smart_order_trigger_log ORDER BY id", String.class);
    }

    // ---------------------------------------------------------------- 台股 ----

    /** 週五收盤武裝的規則，週一 09:05 檢查。股票不在自選股，也沒有人開網頁。 */
    @Test
    void mondayIsCheckedWithQuotesFetchedByTheBackend() throws Exception {
        long id = rule("TW", "2454", "[]", price("GTE", "1"), 1);
        now("2026-12-18T15:20");
        assertThat(smartOrders.runEod("TW")).isEqualTo(1);
        assertThat(armedDate(id)).isEqualTo(MONDAY);
        assertThat(checks.get(id).stage()).isEqualTo(Stage.EOD);

        now("2026-12-21T09:05");
        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-21T09:04:30"), "1480", MONDAY);
        intraday();

        verify(fugle).fetch(org.mockito.ArgumentMatchers.eq(List.of("2454")), any());
        String text = messages(1).get(0);
        assertThat(text).isEqualTo("""
                [條件通知] 測試 條件成立
                範圍：2454（台股）
                階段：盤中條件
                - 價格：目前成交價 大於或等於 1（目前 1500）
                報價時間 09:04:30・富果
                """);
        Check check = checks.get(id);
        assertThat(check.result()).isEqualTo(Result.MET);
        assertThat(check.price()).isEqualByComparingTo("1500");
        assertThat(check.quoteTs()).isEqualTo(taipei("2026-12-21T09:04:30"));
        mvc.perform(get("/api/quotes")).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/smart-order/rules")).andExpect(jsonPath("$[0].armedToday").value(true))
                .andExpect(jsonPath("$[0].lastCheck.stage").value("INTRADAY"))
                .andExpect(jsonPath("$[0].lastCheck.result").value("MET"))
                .andExpect(jsonPath("$[0].lastCheck.price").value(1500))
                .andExpect(jsonPath("$[0].lastCheck.quoteTs").value("2026-12-21T09:04:30+08:00"))
                .andExpect(jsonPath("$[0].lastCheck.skipReason").doesNotExist());
    }

    /** 12/25 行憲紀念日休市：週四收盤武裝到下週一；休市日和 13:31 都不檢查。 */
    @Test
    void holidaysAndAfterCloseAreNotChecked() {
        long id = rule("TW", "2454", "[]", price("GTE", "1"), 5);
        now("2026-12-24T15:20");
        smartOrders.runEod("TW");
        assertThat(armedDate(id)).isEqualTo(LocalDate.of(2026, 12, 28));

        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-25T09:59"), "1480", LocalDate.of(2026, 12, 25));
        now("2026-12-25T10:00");
        assertThat(hours.isOpen("TW")).isFalse();
        intraday();
        now("2026-12-28T13:31");
        intraday();
        verify(fugle, never()).fetch(anyList(), any());
        verify(telegram, never()).notifyAll(anyString());

        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-28T13:30"), "1480", LocalDate.of(2026, 12, 28));
        now("2026-12-28T13:30:30");
        intraday();
        messages(1);
    }

    /** 只有收盤條件的規則：15:15、06:45 與補做，同一個交易日只通知一次。台股規則不會被美股場次判斷。 */
    @Test
    void closeOnlyRuleNotifiesOncePerTradingDay() {
        long id = rule("TW", "2330", "[]", "[]", 5);
        now("2026-12-21T15:15");
        assertThat(smartOrders.runEod("TW")).isEqualTo(1);
        now("2026-12-22T06:45");
        assertThat(smartOrders.runEod("US")).isZero();
        smartOrders.catchUpEod();
        now("2026-12-22T10:00");
        smartOrders.catchUpEod();
        assertThat(messages(1).get(0)).contains("階段：盤後條件").contains("範圍：2330（台股）");
        assertThat(jdbc.queryForObject("SELECT eod_judged_date FROM smart_order_rule WHERE id = ?", LocalDate.class,
                id)).isEqualTo(MONDAY);

        now("2026-12-22T15:15");
        smartOrders.runEod("TW");
        messages(2);
    }

    // ---------------------------------------------------------------- 美股 ----

    /** 冬令：台北 00:30、04:30 都是紐約同一天的盤中；紐約 16:01 不檢查。 */
    @Test
    void usSessionContinuesPastTaipeiMidnightInWinter() {
        long id = rule("US", "AAPL", "[]", price("GTE", "1"), 5);
        now("2026-12-22T06:50");
        smartOrders.runEod("US");
        assertThat(armedDate(id)).isEqualTo(LocalDate.of(2026, 12, 22)); // 紐約日期

        now("2026-12-23T00:30");
        reply(QuoteOrigin.YAHOO, "AAPL", "340", newYork("2026-12-22T11:29:50"), "337", LocalDate.of(2026, 12, 22));
        intraday();
        now("2026-12-23T04:30");
        reply(QuoteOrigin.YAHOO, "AAPL", "341", newYork("2026-12-22T15:29:50"), "337", LocalDate.of(2026, 12, 22));
        intraday();
        now("2026-12-23T05:01");
        intraday();
        List<String> texts = messages(2);
        assertThat(texts.get(1)).contains("範圍：AAPL（美股）").contains("報價時間 04:29:50・Yahoo");
    }

    /** 夏令：台北 00:30 是盤中，04:30 已經收盤。 */
    @Test
    void usSessionInSummer() {
        rule("US", "AAPL", "[]", price("GTE", "1"), 5);
        now("2026-07-14T06:50");
        smartOrders.runEod("US");
        now("2026-07-15T00:30");
        reply(QuoteOrigin.YAHOO, "AAPL", "340", newYork("2026-07-14T12:29:50"), "337", LocalDate.of(2026, 7, 14));
        intraday();
        now("2026-07-15T04:30");
        assertThat(hours.isOpen("US")).isFalse();
        intraday();
        messages(1);
    }

    /** 2026-03-08 開始夏令：前一個週五台北 22:30 開盤，之後的週一 21:30 開盤。 */
    @Test
    void openingTimeAroundDaylightSaving() {
        Map<String, Boolean> cases = Map.of("2026-03-06T22:29", false, "2026-03-06T22:30", true,
                "2026-03-09T21:29", false, "2026-03-09T21:30", true, "2026-11-02T22:29", false,
                "2026-11-02T22:30", true);
        cases.forEach((time, open) -> {
            now(time);
            assertThat(hours.isOpen("US")).as(time).isEqualTo(open);
        });
    }

    // ---------------------------------------------------------------- 喚醒 ----

    /** 休眠錯過 15:15：連續呼叫 20 次，立刻回應，只補做一次。 */
    @Test
    void wakeCatchesUpMissedCloseJudgementOnce() throws Exception {
        rule("TW", "2330", "[]", "[]", 5);
        now("2026-12-21T16:00");
        List<CompletableFuture<String>> calls = callWake(20);
        for (CompletableFuture<String> call : calls) {
            assertThat(call.get(10, TimeUnit.SECONDS)).contains("\"twOpen\":false");
        }
        smartOrders.awaitIdle();
        messages(1);
    }

    /** 盤中連續呼叫 20 次，報價只抓一輪，盤中檢查只做一次。 */
    @Test
    void wakeDuringSessionFetchesOnce() throws Exception {
        long id = rule("TW", "2454", "[]", price("GTE", "1"), 5);
        jdbc.update("UPDATE smart_order_rule SET armed_date = ?, eod_judged_date = ? WHERE id = ?", MONDAY, FRIDAY,
                id);
        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-21T09:59:50"), "1480", MONDAY);
        for (CompletableFuture<String> call : callWake(20)) {
            assertThat(call.get(10, TimeUnit.SECONDS)).contains("\"status\":\"OK\"").contains("\"twOpen\":true");
        }
        smartOrders.awaitIdle();
        ReflectionTestUtils.invokeMethod(quotes, "awaitIdle");
        verify(fugle, times(1)).fetch(anyList(), any());
        messages(1);
        assertThat(checks.get(id).checkedAt()).isEqualTo(taipei("2026-12-21T10:00"));
    }

    /**
     * 同時多次喚醒只會排一次盤中檢查：判斷執行緒開始時清掉「已排隊」，到記下檢查時間之間，
     * 另一個喚醒會再排一次，同一條規則就多送一則通知。反覆很多輪讓這個空檔一定會碰到。
     */
    @Test
    void concurrentWakesQueueOneIntradayCheck() throws Exception {
        long id = rule("TW", "2454", "[]", price("GTE", "1"), 1000);
        jdbc.update("UPDATE smart_order_rule SET armed_date = ?, eod_judged_date = ? WHERE id = ?", MONDAY, FRIDAY,
                id);
        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-21T09:59:50"), "1480", MONDAY);
        int threads = 8;
        ExecutorService callers = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 300; round++) {
                smartOrders.awaitIdle();
                elapsedSeconds.addAndGet(120); // 超過 60 秒沒有檢查，這一輪的喚醒都該檢查
                clearInvocations(telegram);
                java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(threads);
                List<java.util.concurrent.Future<?>> calls = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    calls.add(callers.submit(() -> {
                        start.await();
                        for (int k = 0; k < 20; k++) {
                            smartOrders.wake();
                        }
                        return null;
                    }));
                }
                for (java.util.concurrent.Future<?> call : calls) {
                    call.get(10, TimeUnit.SECONDS);
                }
                smartOrders.awaitIdle();
                verify(telegram, times(1).description("第 " + round + " 輪")).notifyAll(anyString());
            }
        } finally {
            callers.shutdownNow();
        }
    }

    private List<CompletableFuture<String>> callWake(int count) {
        ExecutorService callers = Executors.newFixedThreadPool(count);
        List<CompletableFuture<String>> calls = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return mvc.perform(get("/api/health/wake")).andExpect(status().isOk()).andReturn().getResponse()
                            .getContentAsString();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, callers));
        }
        callers.shutdown();
        return calls;
    }

    // ---------------------------------------------------------------- 沒判斷的原因 ----

    /** 五種報價狀態與「剛啟動」：只有過期、來源不一致寫觸發紀錄；恢復後下一次就正常判斷。 */
    @Test
    void unreliableQuotesAreSkippedWithReasons() {
        long id = rule("TW", "2454", "[]", price("GTE", "1450"), 5);
        long missing = rule("TW", "9999", "[]", price("GTE", "1"), 5);
        jdbc.update("UPDATE smart_order_rule SET armed_date = ?, eod_judged_date = ?", MONDAY, FRIDAY);

        now("2026-12-21T09:30");
        reply(QuoteOrigin.FUGLE, "2454", "1400", taipei("2026-12-18T13:30"), "1390", FRIDAY);
        intraday();
        assertThat(checks.get(id).skipReason()).isEqualTo("今天還沒有成交");
        assertThat(checks.get(missing).skipReason()).isEqualTo("沒有報價");

        now("2026-12-21T09:31");
        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-21T09:30:50"), "1400", MONDAY);
        reply(QuoteOrigin.TWSE_MIS, "2454", "1500", taipei("2026-12-21T09:30:40"), "1400", MONDAY);
        intraday();
        assertThat(checks.get(id).result()).isEqualTo(Result.MET);

        now("2026-12-21T09:33");
        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-21T09:32:50"), "1400", MONDAY);
        reply(QuoteOrigin.TWSE_MIS, "2454", "1400", taipei("2026-12-21T09:32:40"), "1400", MONDAY);
        intraday();
        intraday();
        assertThat(checks.get(id).skipReason()).isEqualTo("報價來源不一致");

        fail(fugle, mis);
        now("2026-12-21T09:39");
        intraday();
        assertThat(checks.get(id).skipReason()).isEqualTo("報價已過期");

        restart();
        intraday();
        assertThat(checks.get(id).skipReason()).isEqualTo("後端剛啟動，報價更新中");
        assertThat(checks.get(id).result()).isEqualTo(Result.SKIPPED);

        respond(fugle, QuoteOrigin.FUGLE);
        respond(mis, QuoteOrigin.TWSE_MIS);
        now("2026-12-21T09:41");
        reply(QuoteOrigin.FUGLE, "2454", "1460", taipei("2026-12-21T09:40:50"), "1400", MONDAY);
        reply(QuoteOrigin.TWSE_MIS, "2454", "1460", taipei("2026-12-21T09:40:40"), "1400", MONDAY);
        intraday();
        assertThat(checks.get(id).result()).isEqualTo(Result.MET);
        assertThat(log()).containsExactly("SENT:", "SKIPPED:報價來源不一致", "SKIPPED:報價已過期", "SENT:");
    }

    // ---------------------------------------------------------------- 最後一次檢查 ----

    /** 結果不變時 5 分鐘才寫一次資料庫；改變時立刻寫；重啟後從資料庫載入。 */
    @Test
    void lastCheckIsWrittenOnlyWhenNeeded() {
        long id = rule("TW", "2454", "[]", price("GTE", "1"), 5);
        Instant start = taipei("2026-12-21T10:00");
        checks.record(id, new Check(start, Stage.INTRADAY, Result.NOT_MET, BigDecimal.TEN, start, null));
        checks.record(id, new Check(start.plusSeconds(270), Stage.INTRADAY, Result.NOT_MET, BigDecimal.ONE, start,
                null));
        assertThat(storedCheckedAt(id)).isEqualTo(start);
        assertThat(checks.get(id).price()).isEqualByComparingTo("1");
        checks.record(id, new Check(start.plusSeconds(300), Stage.INTRADAY, Result.NOT_MET, BigDecimal.ONE, start,
                null));
        assertThat(storedCheckedAt(id)).isEqualTo(start.plusSeconds(300));
        checks.record(id, new Check(start.plusSeconds(330), Stage.INTRADAY, Result.SKIPPED, null, null, "報價已過期"));
        assertThat(storedCheckedAt(id)).isEqualTo(start.plusSeconds(330));

        checks.restart();
        Check loaded = checks.get(id);
        assertThat(loaded.result()).isEqualTo(Result.SKIPPED);
        assertThat(loaded.skipReason()).isEqualTo("報價已過期");
        assertThat(loaded.checkedAt()).isEqualTo(start.plusSeconds(330));
    }

    private Instant storedCheckedAt(long id) {
        return jdbc.queryForObject("SELECT last_checked_at FROM smart_order_rule WHERE id = ?", LocalDateTime.class,
                id).toInstant(java.time.ZoneOffset.UTC);
    }

    // ---------------------------------------------------------------- 休市日 ----

    @Test
    void holidaysAreLoadedAndRefreshedFromTwse() throws Exception {
        assertThat(hours.isTradingDay("TW", LocalDate.of(2026, 12, 25))).isFalse();
        assertThat(hours.isTradingDay("US", LocalDate.of(2026, 12, 25))).isFalse();
        assertThat(hours.isTradingDay("US", LocalDate.of(2027, 7, 5))).isFalse();
        assertThat(hours.nextTradingDay("TW", LocalDate.of(2026, 2, 11))).isEqualTo(LocalDate.of(2026, 2, 23));
        assertThat(hours.isTradingDay("TW", LocalDate.of(2031, 3, 3))).isTrue(); // 沒有資料的年份平日都當交易日

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        String body = """
                [{"Name":"國曆新年開始交易日","Date":"1190102"},{"Name":"市場無交易，僅辦理結算交割作業。","Date":"1190103"},
                {"Name":"春節","Date":"1190105"},{"Name":"春節","Date":"1190104"},{"Name":"錯的","Date":"abc"}]""";
        server.createContext("/", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            MarketCalendar fresh = new MarketCalendar(jdbc, clock,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/holidays");
            assertThat(fresh.refreshTw()).isEqualTo(2);
            assertThat(fresh.refreshTw()).isZero();
            assertThat(fresh.isTradingDay("TW", LocalDate.of(2030, 1, 2))).isTrue();
            assertThat(fresh.isTradingDay("TW", LocalDate.of(2030, 1, 3))).isFalse();
            assertThat(fresh.isTradingDay("TW", LocalDate.of(2030, 1, 4))).isFalse();
            assertThat(new MarketCalendar(jdbc, clock, "http://127.0.0.1:1/none").refreshTw()).isEqualTo(-1);
        } finally {
            server.stop(0);
            jdbc.update("DELETE FROM market_holiday WHERE holiday_date >= ?", LocalDate.of(2030, 1, 1));
            calendar.reload();
        }
    }

    @Test
    void ruleEditClearsTheJudgedDateSoItIsJudgedAgain() throws Exception {
        long id = rule("TW", "2330", "[]", "[]", 5);
        now("2026-12-21T15:20");
        smartOrders.runEod("TW");
        clearInvocations(telegram);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/smart-order/rules/" + id)
                .contentType("application/json").content("""
                        {"name":"改過","scope":"STOCK","market":"TW","code":"2330","active":true,
                        "eodConditions":[],"intradayConditions":[],"conditionLogic":"AND","maxNotificationsPerDay":5}"""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.armedToday").value(false));
        assertThat(smartOrders.runEod("TW")).isEqualTo(1);
        assertThat(messages(1).get(0)).contains("改過");
    }

    /** PM 追加：新增自選股、啟用規則時立刻在背景抓那一檔，不必等下一輪；上一輪才剛抓過也一樣。 */
    @Test
    void newSymbolsAndRulesAreFetchedRightAway() throws Exception {
        quotes.refreshIfDue("TW");
        ReflectionTestUtils.invokeMethod(quotes, "awaitIdle");
        clearInvocations(fugle);
        reply(QuoteOrigin.FUGLE, "2317", "230", taipei("2026-12-21T09:59:50"), "228", MONDAY);
        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-21T09:59:50"), "1480", MONDAY);

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/symbols")
                .contentType("application/json").content("{\"code\":\"2317\",\"market\":\"TW\"}"))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/smart-order/rules")
                .contentType("application/json").content("""
                        {"name":"新規則","scope":"STOCK","market":"TW","code":"2454","active":true,
                        "eodConditions":[],"intradayConditions":[],"conditionLogic":"AND","maxNotificationsPerDay":1}"""))
                .andExpect(status().isOk());
        Thread.sleep(200);
        ReflectionTestUtils.invokeMethod(quotes, "awaitIdle");
        java.util.concurrent.ExecutorService worker = (java.util.concurrent.ExecutorService) ReflectionTestUtils
                .getField(quotes, "worker");
        worker.submit(() -> { }).get(10, TimeUnit.SECONDS);

        verify(fugle).fetch(org.mockito.ArgumentMatchers.eq(List.of("2317")), any());
        verify(fugle).fetch(org.mockito.ArgumentMatchers.eq(List.of("2454")), any());
        assertThat(quotes.view("TW", "2317").price()).isEqualByComparingTo("230");
        assertThat(quotes.view("TW", "2454").price()).isEqualByComparingTo("1500");
        verify(history).onSaved(any());
    }

    /** 008 BE2：通知紀錄存當時的規則快照；規則刪除後仍查得到名稱與代號；舊紀錄是 null。 */
    @Test
    void triggerLogsKeepARuleSnapshot() throws Exception {
        jdbc.update("""
                INSERT INTO smart_order_trigger_log (rule_id, triggered_at, stage, matched_conditions_snapshot,
                notify_status, created_at) VALUES (999, TIMESTAMP '2026-12-01 01:00:00', 'EOD', '[]', 'SENT',
                TIMESTAMP '2026-12-01 01:00:00')""");
        long id = rule("TW", "2454", "[]", price("GTE", "1"), 1);
        now("2026-12-18T15:20");
        smartOrders.runEod("TW");
        now("2026-12-21T09:05");
        reply(QuoteOrigin.FUGLE, "2454", "1500", taipei("2026-12-21T09:04:30"), "1480", MONDAY);
        intraday();
        messages(1);

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/smart-order/rules/" + id)).andExpect(status().isNoContent());
        mvc.perform(get("/api/smart-order/triggers")).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].ruleId").value(id))
                .andExpect(jsonPath("$[0].notifyStatus").value("SENT"))
                .andExpect(jsonPath("$[0].ruleName").value("測試"))
                .andExpect(jsonPath("$[0].ruleScope").value("STOCK"))
                .andExpect(jsonPath("$[0].ruleMarket").value("TW"))
                .andExpect(jsonPath("$[0].ruleCode").value("2454"))
                .andExpect(jsonPath("$[1].ruleId").value(999))
                .andExpect(jsonPath("$[1].ruleName").isEmpty())
                .andExpect(jsonPath("$[1].ruleCode").isEmpty());
    }
}
