package tw.justin.stockwash.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.schedule.MarketHoursService;
import tw.justin.stockwash.smartorder.SmartOrderSchedulerService;
import tw.justin.stockwash.smartorder.TelegramNotifierService;

/** 從抓取到 API 和智慧單的整條流程，只有四個來源、Telegram 和時鐘是假的。 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:quotes;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
@AutoConfigureMockMvc
class QuoteFlowTest {

    private static final LocalDate THURSDAY = LocalDate.of(2026, 12, 17);
    private static final LocalDate FRIDAY = THURSDAY.plusDays(1);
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

    @Autowired
    private QuoteService service;
    @Autowired
    private SmartOrderSchedulerService smartOrders;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mvc;

    private final AtomicLong elapsedSeconds = new AtomicLong();
    private final Map<QuoteOrigin, Map<String, SourceQuote>> replies = new HashMap<>();
    private final ExecutorService callers = Executors.newCachedThreadPool();

    @BeforeEach
    void setUp() {
        for (String table : List.of("clean_quotes", "raw_quotes", "price_history", "market_data_day",
                "smart_order_trigger_log", "smart_order_rule", "tracked_symbol")) {
            jdbc.update("DELETE FROM " + table);
        }
        track("TW", "2330");
        doReturn(ClockConfig.TAIPEI).when(clock).getZone();
        respond(fugle, QuoteOrigin.FUGLE);
        respond(mis, QuoteOrigin.TWSE_MIS);
        respond(yahoo, QuoteOrigin.YAHOO);
        respond(alpaca, QuoteOrigin.ALPACA);
        doReturn(true).when(telegram).notifyAll(anyString());
        ReflectionTestUtils.setField(smartOrders, "schedulerEnabled", true);
        now("2026-12-21T10:00");
        restart();
    }

    @AfterEach
    void tearDown() {
        service.awaitIdle();
        callers.shutdownNow();
        ReflectionTestUtils.setField(smartOrders, "schedulerEnabled", false);
    }

    // ---------------------------------------------------------------- 工具 ----

    private void respond(QuoteFeed feed, QuoteOrigin origin) {
        replies.putIfAbsent(origin, new HashMap<>());
        doReturn(origin).when(feed).origin();
        doAnswer(call -> new HashMap<>(replies.get(origin))).when(feed).fetch(anyList(), any());
    }

    private void fail(QuoteFeed... feeds) {
        for (QuoteFeed feed : feeds) {
            doThrow(new IllegalStateException("down")).when(feed).fetch(anyList(), any());
        }
    }

    /** 忘掉記憶體，下次讀取時從資料庫載入。 */
    private void restart() {
        service.awaitIdle();
        service.restart(() -> TimeUnit.SECONDS.toNanos(elapsedSeconds.get()));
    }

    private void now(String taipei) {
        doReturn(taipei(taipei)).when(clock).instant();
    }

    private static Instant taipei(String time) {
        return LocalDateTime.parse(time).atZone(ClockConfig.TAIPEI).toInstant();
    }

    private static Instant newYork(String time) {
        return LocalDateTime.parse(time).atZone(MarketHoursService.NEW_YORK).toInstant();
    }

    private void track(String market, String code) {
        jdbc.update("INSERT INTO tracked_symbol (code, market, created_at) VALUES (?,?,CURRENT_TIMESTAMP)", code,
                market);
    }

    private void reply(QuoteOrigin origin, String code, String price, Instant tradeTime, String reference,
            LocalDate referenceDate) {
        replies.get(origin).put(code, new SourceQuote(code, origin, decimal(price), tradeTime, decimal(reference),
                referenceDate));
    }

    /** 2330，比較基準是 2125，和成交同一天。 */
    private void tw(QuoteOrigin origin, String price, String time) {
        reply(origin, "2330", price, taipei(time), "2125", LocalDateTime.parse(time).toLocalDate());
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private void daily(String code, LocalDate date, String close, Instant fetchedAt) {
        jdbc.update("INSERT INTO price_history (code, trade_date, close_price, fetched_at) VALUES (?,?,?,?)", code,
                date, decimal(close), LocalDateTime.ofInstant(fetchedAt, ZoneOffset.UTC));
    }

    private void twDaily(LocalDate date, String close) {
        daily("2330", date, close, date.atTime(15, 0).atZone(ClockConfig.TAIPEI).toInstant());
    }

    private void marketDay(LocalDate date, String status) {
        for (String source : List.of("TWSE_PRICE", "TPEX_PRICE")) {
            jdbc.update("INSERT INTO market_data_day (source, trade_date, status, row_count, fetched_at)"
                    + " VALUES (?,?,?,0,CURRENT_TIMESTAMP)", source, date, status);
        }
    }

    private QuoteView view() {
        return service.view("TW", "2330");
    }

    private void readAndWait(String market) {
        service.refreshIfDue(market);
        service.awaitIdle();
    }

    /** 過了 60 秒再讀一次，並等背景抓完。 */
    private QuoteView refreshed(String market, String code) {
        elapsedSeconds.addAndGet(60);
        readAndWait(market);
        return service.view(market, code);
    }

    private QuoteView refreshed() {
        return refreshed("TW", "2330");
    }

    private int count(String table, String code) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE symbol = ?", Integer.class, code);
    }

    // ---------------------------------------------------------------- 採用哪個價格 ----

    /** spec 現象 1：以前會顯示兩個價格的平均。 */
    @Test
    void usesPrimaryPriceInsteadOfAverage() throws Exception {
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T09:59:50");
        tw(QuoteOrigin.TWSE_MIS, "2190", "2026-12-21T09:59:45");
        refreshed();

        mvc.perform(get("/api/quotes").param("market", "TW")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].symbol").value("2330"))
                .andExpect(jsonPath("$[0].price").value(2195))
                .andExpect(jsonPath("$[0].change").value(70))
                .andExpect(jsonPath("$[0].changePct").value(3.2941))
                .andExpect(jsonPath("$[0].referencePrice").value(2125))
                .andExpect(jsonPath("$[0].referenceType").value("EXCHANGE"))
                .andExpect(jsonPath("$[0].tradeDate").value("2026-12-21"))
                .andExpect(jsonPath("$[0].ts").value("2026-12-21T09:59:50+08:00"))
                .andExpect(jsonPath("$[0].fetchedAt").value("2026-12-21T10:00:00+08:00"))
                .andExpect(jsonPath("$[0].source").value("FUGLE"))
                .andExpect(jsonPath("$[0].checkSource").value("TWSE_MIS"))
                .andExpect(jsonPath("$[0].deviationPct").value(0.2278))
                .andExpect(jsonPath("$[0].status").value("OK"));
    }

    @Test
    void switchesToBackupAndBack() {
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T09:59:50");
        tw(QuoteOrigin.TWSE_MIS, "2190", "2026-12-21T09:59:45");
        assertThat(refreshed().source()).isEqualTo(QuoteOrigin.FUGLE);

        fail(fugle);
        QuoteView backup = refreshed();
        assertThat(backup.source()).isEqualTo(QuoteOrigin.TWSE_MIS);
        assertThat(backup.price()).isEqualByComparingTo("2190");
        assertThat(backup.checkSource()).isNull();
        assertThat(backup.deviationPct()).isNull();
        assertThat(backup.status()).isEqualTo(QuoteStatus.OK);

        respond(fugle, QuoteOrigin.FUGLE);
        assertThat(refreshed().source()).isEqualTo(QuoteOrigin.FUGLE);
    }

    /** 主要來源還停在上一個交易日，備援已經有今天的成交。 */
    @Test
    void backupWithTodaysTradeWins() {
        tw(QuoteOrigin.FUGLE, "2125", "2026-12-18T13:30");
        tw(QuoteOrigin.TWSE_MIS, "2190", "2026-12-21T09:59:45");
        assertThat(refreshed().source()).isEqualTo(QuoteOrigin.TWSE_MIS);
    }

    @Test
    void futureTradeTimeIsIgnored() {
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T13:30");
        tw(QuoteOrigin.TWSE_MIS, "2190", "2026-12-21T09:59:45");
        assertThat(refreshed().source()).isEqualTo(QuoteOrigin.TWSE_MIS);
    }

    // ---------------------------------------------------------------- 漲跌 ----

    /** 除權息日：前一日收盤 59.1，交易所基準價 57.85。 */
    @Test
    void exDividendDayUsesExchangeReference() {
        track("TW", "00713");
        daily("00713", FRIDAY, "59.1", taipei("2026-12-18T15:00"));
        reply(QuoteOrigin.TWSE_MIS, "00713", "58.2", taipei("2026-12-21T09:59"), "57.85", MONDAY);
        QuoteView view = refreshed("TW", "00713");

        assertThat(view.change()).isEqualByComparingTo("0.35");
        assertThat(view.changePct()).isEqualByComparingTo("0.6050");
        assertThat(view.referenceType()).isEqualTo(ReferenceType.EXCHANGE);
    }

    /** 開盤前來源已經給今天的基準，但成交價還是上週五的，不能混在一起算。 */
    @Test
    void beforeOpenDoesNotMixTodaysReferenceWithLastTrade() {
        now("2026-12-21T08:40");
        twDaily(THURSDAY, "2090");
        reply(QuoteOrigin.FUGLE, "2330", "2125", taipei("2026-12-18T13:30"), "2110", MONDAY);
        QuoteView view = refreshed();

        assertThat(view.price()).isEqualByComparingTo("2125");
        assertThat(view.change()).isEqualByComparingTo("35");
        assertThat(view.referenceType()).isEqualTo(ReferenceType.PREVIOUS_CLOSE);
        assertThat(view.tradeDate()).isEqualTo(FRIDAY);
        assertThat(view.status()).isEqualTo(QuoteStatus.CLOSED);
    }

    @Test
    void referenceIsKeptWhenLaterRepliesOmitIt() {
        tw(QuoteOrigin.TWSE_MIS, "2190", "2026-12-21T09:59");
        refreshed();
        restart();
        reply(QuoteOrigin.TWSE_MIS, "2330", "2200", taipei("2026-12-21T10:00"), null, null);
        QuoteView view = refreshed();

        assertThat(view.change()).isEqualByComparingTo("75");
        assertThat(view.referenceType()).isEqualTo(ReferenceType.EXCHANGE);
    }

    /** 台股用日線當基準時，中間不能有沒確認過的平日。 */
    @Test
    void dailyReferenceIsNotUsedAcrossMissingDays() {
        twDaily(THURSDAY, "2090");
        reply(QuoteOrigin.TWSE_MIS, "2330", "2190", taipei("2026-12-21T09:59"), null, null);
        QuoteView view = refreshed();
        assertThat(view.price()).isEqualByComparingTo("2190");
        assertThat(view.changePct()).isNull();
        assertThat(view.reference()).isNull();

        marketDay(FRIDAY, "NO_DATA"); // 確認那天休市
        assertThat(view().change()).isEqualByComparingTo("100");
    }

    @Test
    void usStockUsesPreviousCloseAndKeepsFridayOverTheWeekend() {
        track("US", "AAPL");
        now("2026-12-20T14:00");
        reply(QuoteOrigin.YAHOO, "AAPL", "337.76", newYork("2026-12-18T16:00"), "328.73", FRIDAY);
        reply(QuoteOrigin.ALPACA, "AAPL", "337.5", newYork("2026-12-18T15:50"), null, null);
        QuoteView view = refreshed("US", "AAPL");

        assertThat(view.price()).isEqualByComparingTo("337.76");
        assertThat(view.changePct()).isEqualByComparingTo("2.7469");
        assertThat(view.referenceType()).isEqualTo(ReferenceType.PREVIOUS_CLOSE);
        assertThat(view.status()).isEqualTo(QuoteStatus.CLOSED);
        assertThat(view.checkSource()).isEqualTo(QuoteOrigin.ALPACA); // 收盤後不要求成交時間接近
    }

    // ---------------------------------------------------------------- 狀態 ----

    @Test
    void staleAfterFiveMinutesWithoutSuccessfulFetch() {
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T10:00");
        tw(QuoteOrigin.TWSE_MIS, "2195", "2026-12-21T10:00");
        refreshed();
        fail(fugle, mis);
        now("2026-12-21T10:05");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.OK);
        now("2026-12-21T10:05:01");
        QuoteView view = refreshed();
        assertThat(view.status()).isEqualTo(QuoteStatus.STALE);
        assertThat(view.price()).isEqualByComparingTo("2195");
    }

    /** 很久沒成交：檢查來源也沒有更新的成交就是冷門股，不算過期。 */
    @Test
    void illiquidStockIsNotStale() {
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T09:30");
        tw(QuoteOrigin.TWSE_MIS, "2195", "2026-12-21T09:34:59");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.OK);

        tw(QuoteOrigin.TWSE_MIS, "2195", "2026-12-21T09:35");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.STALE);

        replies.get(QuoteOrigin.TWSE_MIS).clear();
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.STALE);
    }

    @Test
    void mismatchOnlyAboveTwoPercentAndOnlyForCloseTrades() {
        tw(QuoteOrigin.FUGLE, "1000", "2026-12-21T09:59");
        tw(QuoteOrigin.TWSE_MIS, "1020", "2026-12-21T09:59");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.OK);

        tw(QuoteOrigin.TWSE_MIS, "979.9", "2026-12-21T09:59");
        QuoteView view = refreshed();
        assertThat(view.status()).isEqualTo(QuoteStatus.MISMATCH);
        assertThat(view.price()).isEqualByComparingTo("1000");
        assertThat(view.deviationPct()).isEqualByComparingTo("2.01");

        tw(QuoteOrigin.TWSE_MIS, "900", "2026-12-21T09:53:59");
        view = refreshed();
        assertThat(view.status()).isEqualTo(QuoteStatus.OK);
        assertThat(view.checkSource()).isNull();
    }

    @Test
    void intradayPriceIsNotTheClosingPrice() {
        now("2026-12-21T13:20");
        tw(QuoteOrigin.FUGLE, "2190", "2026-12-21T13:20");
        tw(QuoteOrigin.TWSE_MIS, "2190", "2026-12-21T13:20");
        refreshed();
        now("2026-12-21T14:00");
        assertThat(view().status()).isEqualTo(QuoteStatus.STALE);

        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T13:30");
        QuoteView view = refreshed(); // 收盤後自動補一次
        assertThat(view.price()).isEqualByComparingTo("2195");
        assertThat(view.status()).isEqualTo(QuoteStatus.CLOSED);

        clearInvocations(fugle);
        refreshed(); // 已有收盤價，不再抓
        verify(fugle, never()).fetch(anyList(), any());
    }

    /** 盤中抓完就沒人開網頁，隔天改用日線收盤價。 */
    @Test
    void oldIntradayPriceIsReplacedByDailyClose() {
        now("2026-12-18T11:00");
        reply(QuoteOrigin.TWSE_MIS, "2330", "2100", taipei("2026-12-18T10:59"), "2090", FRIDAY);
        refreshed();
        twDaily(FRIDAY, "2125");
        now("2026-12-19T10:00");
        fail(fugle, mis);
        QuoteView view = refreshed();

        assertThat(view.source()).isEqualTo(QuoteOrigin.DAILY_CLOSE);
        assertThat(view.price()).isEqualByComparingTo("2125");
        assertThat(view.tradeTime()).isNull();
        assertThat(view.change()).isEqualByComparingTo("35"); // 沿用同一天先前拿到的基準價
        assertThat(view.status()).isEqualTo(QuoteStatus.CLOSED);
    }

    /** 收盤價和盤中最後一次抓到的相同時，重新啟動後仍要知道它是收盤價。 */
    @Test
    void unchangedCloseSurvivesRestart() {
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T13:30");
        now("2026-12-21T13:30:30");
        refreshed();
        now("2026-12-21T13:35");
        refreshed();
        assertThat(count("clean_quotes", "2330")).isEqualTo(1);
        restart();
        now("2026-12-21T20:00");
        assertThat(view().status()).isEqualTo(QuoteStatus.CLOSED);
    }

    /** 程式不認得假日，但報價的交易日早於今天。沒有檢查來源也一樣。 */
    @Test
    void holidayShowsLastClose() {
        tw(QuoteOrigin.FUGLE, "2125", "2026-12-18T13:30");
        QuoteView view = refreshed();
        assertThat(view.status()).isEqualTo(QuoteStatus.CLOSED);
        assertThat(view.tradeDate()).isEqualTo(FRIDAY);
        now("2026-12-21T15:00");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.CLOSED);
    }

    /** 今天還沒有成交的股票：來源有回應、但沒有價格，顯示日線收盤價。 */
    @Test
    void stockWithoutTradesTodayShowsDailyClose() {
        twDaily(FRIDAY, "2125");
        reply(QuoteOrigin.TWSE_MIS, "2330", null, null, "2125", MONDAY);
        QuoteView view = refreshed();
        assertThat(view.source()).isEqualTo(QuoteOrigin.DAILY_CLOSE);
        assertThat(view.status()).isEqualTo(QuoteStatus.CLOSED);
    }

    @Test
    void stockWithoutAnyPriceStillHasARow() throws Exception {
        mvc.perform(get("/api/quotes")).andExpect(jsonPath("$[0].status").value("NO_DATA"))
                .andExpect(jsonPath("$[0]").value(hasKey("price")))
                .andExpect(jsonPath("$[0].price").value(nullValue()));
    }

    /** 美股盤中按「更新」存下來的日線不是收盤價。 */
    @Test
    void usDailyBarSavedDuringTheSessionIsNotAClose() {
        track("US", "AAPL");
        daily("AAPL", THURSDAY, "328.73", newYork("2026-12-18T10:00"));
        daily("AAPL", FRIDAY, "330", newYork("2026-12-18T10:00"));
        now("2026-12-20T14:00");
        assertThat(service.view("US", "AAPL").price()).isEqualByComparingTo("328.73");
    }

    // ---------------------------------------------------------------- 補抓 ----

    @Test
    void simultaneousReadersShareOneFetch() throws Exception {
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T10:00");
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            release.await(20, TimeUnit.SECONDS);
            return new HashMap<>(replies.get(QuoteOrigin.FUGLE));
        }).when(fugle).fetch(anyList(), any());

        List<CompletableFuture<String>> readers = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            readers.add(call("/api/quotes"));
        }
        // 來源還沒回覆，讀取就要全部完成
        CompletableFuture.allOf(readers.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
        assertThat(readers).allSatisfy(reader -> assertThat(reader.join()).contains("NO_DATA"));

        CompletableFuture<String> button = call("/api/ingestion/run");
        Thread.sleep(300);
        assertThat(button).isNotDone();
        release.countDown();
        assertThat(button.get(10, TimeUnit.SECONDS)).contains("2195");
        verify(fugle, times(1)).fetch(anyList(), any());
        verify(mis, times(1)).fetch(anyList(), any());
    }

    private CompletableFuture<String> call(String path) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return mvc.perform(get(path)).andReturn().getResponse().getContentAsString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, callers);
    }

    @Test
    void readsWithinSixtySecondsDoNotFetchAgainEvenAfterFailure() {
        fail(fugle, mis);
        readAndWait("TW");
        elapsedSeconds.addAndGet(59);
        readAndWait("TW");
        verify(fugle, times(1)).fetch(anyList(), any());
        elapsedSeconds.addAndGet(1);
        readAndWait("TW");
        verify(fugle, times(2)).fetch(anyList(), any());
    }

    @Test
    void buttonDoesNotFetchTwiceWithinTenSeconds() {
        service.refreshNow();
        elapsedSeconds.addAndGet(9);
        service.refreshNow();
        verify(fugle, times(1)).fetch(anyList(), any());
        elapsedSeconds.addAndGet(1);
        service.refreshNow();
        verify(fugle, times(2)).fetch(anyList(), any());
    }

    /** 週末只補還沒有報價的那一檔。 */
    @Test
    void newlyAddedStockIsFetchedOutsideTradingHours() {
        now("2026-12-19T10:00");
        tw(QuoteOrigin.FUGLE, "2125", "2026-12-18T13:30");
        refreshed();
        track("TW", "2317");
        clearInvocations(fugle);
        refreshed();
        verify(fugle).fetch(eq(List.of("2317")), any());
    }

    // ---------------------------------------------------------------- 存檔 ----

    @Test
    void unchangedQuotesAreStoredOnceAndOldRowsAreRemoved() throws Exception {
        LocalDateTime old = LocalDateTime.of(2026, 11, 1, 0, 0);
        for (int i = 0; i < 3; i++) {
            jdbc.update("INSERT INTO clean_quotes (symbol, market, price, ts) VALUES ('2330','TW',2160,?)", old);
            jdbc.update("INSERT INTO clean_quotes (symbol, market, price, ts) VALUES ('9999','TW',1,?)", old);
            jdbc.update("INSERT INTO raw_quotes (symbol, market, source, price, fetched_at)"
                    + " VALUES ('9999','TW','FUGLE_WS',1,?)", old);
        }
        restart();
        assertThat(view().price()).isNull(); // 舊的平均價不採用

        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T09:59");
        tw(QuoteOrigin.TWSE_MIS, "2195", "2026-12-21T09:59");
        refreshed();
        refreshed();
        assertThat(count("clean_quotes", "2330")).isEqualTo(1);
        assertThat(count("clean_quotes", "9999")).isEqualTo(1);
        assertThat(count("raw_quotes", "2330")).isEqualTo(2);
        assertThat(count("raw_quotes", "9999")).isEqualTo(1);
        mvc.perform(get("/api/quotes/2330/history")).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].ts").value("2026-12-21T09:59:00+08:00"))
                .andExpect(jsonPath("$[0].price").value(2195));
        mvc.perform(get("/api/signals/run")).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- 智慧單 ----

    private void rule(String indicator, String value) {
        String condition = "[{\"indicatorKey\":\"" + indicator + "\",\"operator\":\"GTE\",\"value\":\"" + value
                + "\"}]";
        jdbc.update("""
                INSERT INTO smart_order_rule (name, scope, market, code, eod_conditions_json,
                intraday_conditions_json, armed_date, created_at, updated_at)
                VALUES ('測試','STOCK','TW','2330','[]',?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)""", condition,
                MONDAY);
    }

    private List<String> log() {
        return jdbc.queryForList("SELECT notify_status || ':' || COALESCE(error_message, '')"
                + " FROM smart_order_trigger_log ORDER BY id", String.class);
    }

    @Test
    void smartOrderUsesTheSameChangeAsTheWebsite() {
        twDaily(FRIDAY, "2000"); // 用日線算會是 9.75%
        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T10:00");
        refreshed();
        rule("PRICE_CHANGE_PCT", "3.3");
        smartOrders.intradayCheckJob();
        verify(telegram, never()).notifyAll(anyString());

        jdbc.update("DELETE FROM smart_order_rule");
        rule("PRICE_CHANGE_PCT", "3.29");
        smartOrders.intradayCheckJob();
        verify(telegram).notifyAll(anyString());
        assertThat(log()).containsExactly("SENT:");
    }

    @Test
    void smartOrderSkipsUnreliableQuotesAndLogsOncePerReason() {
        rule("PRICE_LAST", "1");
        fail(fugle, mis);
        assertThat(view().status()).isEqualTo(QuoteStatus.NO_DATA);
        smartOrders.intradayCheckJob();
        respond(fugle, QuoteOrigin.FUGLE);
        respond(mis, QuoteOrigin.TWSE_MIS);
        tw(QuoteOrigin.FUGLE, "2125", "2026-12-18T13:30");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.CLOSED);
        smartOrders.intradayCheckJob();
        assertThat(log()).isEmpty();

        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T10:00");
        tw(QuoteOrigin.TWSE_MIS, "2100", "2026-12-21T10:00");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.MISMATCH);
        smartOrders.intradayCheckJob();
        smartOrders.intradayCheckJob();

        now("2026-12-21T10:06");
        assertThat(view().status()).isEqualTo(QuoteStatus.STALE);
        smartOrders.intradayCheckJob();
        smartOrders.intradayCheckJob();
        assertThat(log()).containsExactly("SKIPPED:報價來源不一致", "SKIPPED:報價已過期");
        verify(telegram, never()).notifyAll(anyString());

        tw(QuoteOrigin.FUGLE, "2195", "2026-12-21T10:06");
        tw(QuoteOrigin.TWSE_MIS, "2195", "2026-12-21T10:06");
        assertThat(refreshed().status()).isEqualTo(QuoteStatus.OK);
        smartOrders.intradayCheckJob(); // 跳過不佔通知次數
        verify(telegram).notifyAll(anyString());
    }

    /** 沒用到報價的條件照舊判斷：當日量是近 20 日均量的 2 倍左右。 */
    @Test
    void smartOrderWithoutQuoteConditionsIsNotSkipped() {
        for (int i = 0; i < 20; i++) {
            twDaily(FRIDAY.minusDays(i), "2125");
        }
        jdbc.update("UPDATE price_history SET volume = CASE WHEN trade_date = ? THEN 2000 ELSE 1000 END", FRIDAY);
        assertThat(view().status()).isEqualTo(QuoteStatus.STALE);
        rule("VOLUME_RATIO", "1.5");
        smartOrders.intradayCheckJob();
        assertThat(log()).containsExactly("SENT:");
    }
}
