package tw.justin.stockwash.screener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.job.JobLockStore;
import tw.justin.stockwash.macro.MacroIngestionService;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.market.MarketDataClient;
import tw.justin.stockwash.market.MarketRows;
import tw.justin.stockwash.market.MarketSource;
import tw.justin.stockwash.market.SourceException;
import tw.justin.stockwash.market.TwDates;
import tw.justin.stockwash.smartorder.TelegramNotifierService;
import tw.justin.stockwash.smartorder.TelegramNotifierService.Delivery;

/**
 * 從觸發到推播的整條流程，只把外部來源換成假的。
 * 2330 一路上漲加法人買超（偏多），6488 一路下跌加法人賣超（偏空），1101 成交金額太小。
 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:flow;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false", "stockwash.my-strategy.data-sync-enabled=false", "stockwash.screener.backfill-days=65",
        "stockwash.screener.trigger-token=test-trigger" })
@AutoConfigureMockMvc
class ScreenerFlowTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 14);
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final String TOKEN = "Bearer test-trigger";
    private static final BigDecimal TWO = BigDecimal.valueOf(2);

    @MockitoBean
    private MarketDataClient client;
    @MockitoBean
    private MacroIngestionService macro;
    @MockitoBean
    private YahooMinuteClient yahoo;
    @MockitoBean
    private TelegramNotifierService telegram;
    @MockitoBean
    private Clock clock;

    @Autowired
    private ScreenerRunService runService;
    @Autowired
    private ScreenerRunStore runStore;
    @Autowired
    private JobLockStore locks;
    @Autowired
    private ScreenerStore store;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mvc;

    private final Set<LocalDate> holidays = new HashSet<>();
    /** 收盤後才公布，測試用它控制「今天」的股價出來了沒。 */
    private LocalDate publishedUpTo;

    @BeforeEach
    void setUp() throws Exception {
        for (String table : List.of("screener_control", "screener_outcome", "screener_prediction", "screener_day",
                "screener_run", "market_data_day", "stock_listing", "price_history", "chip_metric",
                "fundamental_metric", "market_chip_summary")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("UPDATE screener_lock SET owner = NULL, run_id = NULL, heartbeat_at = NULL");
        holidays.clear();
        publishedUpTo = LocalDate.of(2026, 12, 31);
        doReturn(ClockConfig.TAIPEI).when(clock).getZone();
        now("2026-12-14T22:07");
        sourcesWork();
        doReturn(Delivery.SENT).when(telegram).broadcast(anyString());
        doReturn(Optional.empty()).when(yahoo).fetch(anyString(), any(), any());
    }

    private void now(String taipei) {
        doReturn(LocalDateTime.parse(taipei).atZone(ClockConfig.TAIPEI).toInstant()).when(clock).instant();
    }

    // ---------------------------------------------------------------- 假來源 ----

    private void sourcesWork() throws Exception {
        doAnswer(call -> {
            Exchange exchange = call.getArgument(0);
            LocalDate date = call.getArgument(1);
            requirePublished(MarketSource.price(exchange), date);
            return exchange == Exchange.TWSE
                    ? List.of(price("2330", date, 1, 1_000_000), price("1101", date, 0, 1_000))
                    : List.of(price("6488", date, -1, 1_000_000));
        }).when(client).prices(any(), any(), any());
        doAnswer(call -> {
            Exchange exchange = call.getArgument(0);
            requirePublished(MarketSource.institutional(exchange), call.getArgument(1));
            return exchange == Exchange.TWSE ? List.of(new MarketRows.Institutional("2330", 5000, 0, 0, 5000))
                    : List.of(new MarketRows.Institutional("6488", -5000, 0, 0, -5000));
        }).when(client).institutional(any(), any(), any(), any());
        doAnswer(call -> List.of(new MarketRows.Margin(code(call.getArgument(0)), 100L, 0L, 1L, 0L))).when(client)
                .margin(any(), any(), any(), any());
        doAnswer(call -> List.of(new MarketRows.Valuation(code(call.getArgument(0)), BigDecimal.TEN, BigDecimal.ONE,
                BigDecimal.ONE))).when(client).valuations(any(), any(), any());
        doAnswer(call -> List.of(new MarketRows.Revenue(code(call.getArgument(0)), "11511", 1L, BigDecimal.ZERO,
                BigDecimal.ZERO))).when(client).revenues(any(), any());
        doReturn(List.of()).when(macro).refresh();
    }

    private static String code(Exchange exchange) {
        return exchange == Exchange.TWSE ? "2330" : "6488";
    }

    private void requirePublished(MarketSource source, LocalDate date) {
        if (date.isAfter(publishedUpTo) || holidays.contains(date)) {
            throw new SourceException(source, SourceException.Kind.NO_DATA, "沒有資料");
        }
    }

    /** 每個交易日漲跌 slope 元，最後幾天加速讓 MACD 有方向。高低各差 2 元。 */
    private static MarketRows.Price price(String code, LocalDate date, int slope, long shares) {
        long days = ChronoUnit.DAYS.between(LocalDate.of(2026, 6, 1), date);
        long extra = Math.max(0, ChronoUnit.DAYS.between(LocalDate.of(2026, 12, 1), date)) * 3;
        BigDecimal close = BigDecimal.valueOf(500 + slope * (days + extra));
        return new MarketRows.Price(code, "名稱" + code, close, close.add(TWO), close.subtract(TWO),
                close, shares, close.longValue() * shares);
    }

    private static SourceException failure(MarketSource source) {
        return new SourceException(source, SourceException.Kind.FAILED, "HTTP 500");
    }

    // ---------------------------------------------------------------- 執行 ----

    private ScreenerRunStore.Run trigger() throws InterruptedException {
        long id = runService.trigger().run().id();
        for (int i = 0; i < 600; i++) {
            ScreenerRunStore.Run run = runStore.find(id).orElseThrow();
            boolean unlocked = jdbc.queryForObject("SELECT owner FROM screener_lock WHERE id = 1", String.class) == null;
            if (run.status() != ScreenerRunStore.Status.RUNNING && unlocked) {
                return run;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("30 秒內沒有結束");
    }

    private void assertNotPublished(ScreenerRunStore.Status status, MarketSource source) throws Exception {
        ScreenerRunStore.Run run = trigger();
        assertThat(run.status()).as(String.valueOf(source)).isEqualTo(status);
        assertThat(run.failedSource()).isEqualTo(source == null ? null : source.name());
        assertThat(store.day(run.dataDate())).isEmpty();
    }

    @Test
    void publishesOnceAndNeverChangesPredictions() throws Exception {
        assertThat(trigger().status()).isEqualTo(ScreenerRunStore.Status.COMPLETED);
        ScreenerStore.Day day = store.day(MONDAY).orElseThrow();
        List<ScreenerStore.Prediction> first = store.predictions(MONDAY);
        assertThat(first).extracting(ScreenerStore.Prediction::direction, ScreenerStore.Prediction::code)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(Direction.LONG, "2330"),
                        org.assertj.core.groups.Tuple.tuple(Direction.SHORT, "6488"));
        assertThat(day.scannedTwse()).isEqualTo(2);
        assertThat(day.scannedTpex()).isEqualTo(1);
        assertThat(day.eligibleCount()).as("1101 成交金額不足").isEqualTo(2);

        // 同一資料日再觸發：不重新抓資料、不重推、預測不變
        clearInvocations(client, telegram);
        ScreenerRunService.Trigger again = runService.trigger();
        assertThat(again.active()).isFalse();
        assertThat(again.run().status()).isEqualTo(ScreenerRunStore.Status.COMPLETED);
        verify(client, never()).prices(any(), any(), any());
        verify(telegram, never()).broadcast(anyString());
        assertThat(store.predictions(MONDAY)).isEqualTo(first);

        // /api/scoring 和篩選的分數、資料日相同
        mvc.perform(get("/api/scoring/2330").param("market", "TW")).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataDate").value("2026-12-14")).andExpect(
                        jsonPath("$.horizons[?(@.horizon == 'SHORT')].score").value(first.get(0).shortScore().doubleValue()));
    }

    /** 存託憑證和 2330 的走勢、籌碼完全相同，如果當成普通股一定會入選。 */
    @Test
    void trackedDepositaryReceiptIsStoredAndScoredButNotScanned() throws Exception {
        doAnswer(call -> {
            LocalDate date = call.getArgument(1);
            requirePublished(MarketSource.TWSE_PRICE, date);
            return List.of(price("2330", date, 1, 1_000_000), price("9105", date, 1, 1_000_000)).stream()
                    .filter(row -> call.<java.util.function.Predicate<String>>getArgument(2).test(row.code())).toList();
        }).when(client).prices(eq(Exchange.TWSE), any(), any());
        doAnswer(call -> List.of(new MarketRows.Institutional("2330", 5000, 0, 0, 5000),
                new MarketRows.Institutional("9105", 5000, 0, 0, 5000)).stream()
                .filter(row -> call.<java.util.function.Predicate<String>>getArgument(2).test(row.code())).toList())
                .when(client).institutional(eq(Exchange.TWSE), any(), any(), any());
        jdbc.update("DELETE FROM tracked_symbol WHERE code = '9105'");
        mvc.perform(post("/api/symbols").contentType("application/json")
                .content("{\"code\":\"9105\",\"market\":\"TW\",\"nameZh\":\"泰金寶-DR\",\"nameEn\":\"\"}"))
                .andExpect(status().is2xxSuccessful());
        try {
            trigger();
            now("2026-12-15T22:07");
            trigger();
        } finally {
            jdbc.update("DELETE FROM tracked_symbol WHERE code = '9105'");
        }

        ScreenerStore.Day day = store.day(MONDAY).orElseThrow();
        assertThat(List.of(day.scannedTwse(), day.scannedTpex(), day.eligibleCount())).containsExactly(1, 1, 2);
        assertThat(store.predictions(MONDAY)).extracting(ScreenerStore.Prediction::code).containsExactly("2330",
                "6488");
        assertThat(store.controls(null, null)).extracting(ScreenerStore.Control::controlSample).containsOnly(2);

        double score = store.predictions(TUESDAY).get(0).shortScore().doubleValue();
        mvc.perform(get("/api/scoring/9105").param("market", "TW")).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataDate").value("2026-12-15"))
                .andExpect(jsonPath("$.horizons[?(@.horizon == 'SHORT')].score").value(score));
    }

    @Test
    void anyMissingSourceBlocksPublishing() throws Exception {
        publishedUpTo = MONDAY.minusDays(1);
        assertNotPublished(ScreenerRunStore.Status.WAITING_SOURCE, MarketSource.TWSE_PRICE);
        publishedUpTo = MONDAY;

        doThrow(failure(MarketSource.TPEX_INSTITUTIONAL)).when(client).institutional(eq(Exchange.TPEX), eq(MONDAY),
                any(), any());
        assertNotPublished(ScreenerRunStore.Status.FAILED, MarketSource.TPEX_INSTITUTIONAL);
        sourcesWork();
        doThrow(new SourceException(MarketSource.TWSE_MARGIN, SourceException.Kind.NO_DATA, "")).when(client)
                .margin(eq(Exchange.TWSE), eq(MONDAY), any(), any());
        assertNotPublished(ScreenerRunStore.Status.WAITING_SOURCE, MarketSource.TWSE_MARGIN);
        sourcesWork();
        doThrow(failure(MarketSource.TWSE_REVENUE)).when(client).revenues(eq(Exchange.TWSE), any());
        assertNotPublished(ScreenerRunStore.Status.FAILED, MarketSource.TWSE_REVENUE);
        sourcesWork();
        doThrow(new IllegalStateException("macro")).when(macro).refresh();
        assertNotPublished(ScreenerRunStore.Status.FAILED, MarketSource.MACRO);
        verify(telegram, never()).broadcast(anyString());

        sourcesWork();
        assertThat(trigger().status()).isEqualTo(ScreenerRunStore.Status.COMPLETED);
    }

    @Test
    void holidayAndExpiredDaysHaveNoList() throws Exception {
        holidays.add(MONDAY);
        assertNotPublished(ScreenerRunStore.Status.WAITING_SOURCE, MarketSource.TWSE_PRICE);
        now("2026-12-15T06:37");
        assertNotPublished(ScreenerRunStore.Status.NON_TRADING_DAY, null);
        now("2026-12-16T09:00"); // 資料日 12/15，已經開盤
        assertNotPublished(ScreenerRunStore.Status.EXPIRED, null);
    }

    @Test
    void retriesOnlyNotificationsThatSurelyFailed() throws Exception {
        doReturn(Delivery.FAILED).when(telegram).broadcast(anyString());
        assertThat(trigger().status()).isEqualTo(ScreenerRunStore.Status.COMPLETED);
        assertThat(store.day(MONDAY).orElseThrow().notification()).isEqualTo("FAILED");

        doReturn(Delivery.UNCERTAIN).when(telegram).broadcast(anyString());
        trigger();
        assertThat(store.day(MONDAY).orElseThrow().notification()).isEqualTo("UNCERTAIN");

        doReturn(Delivery.SENT).when(telegram).broadcast(anyString());
        trigger();
        verify(telegram, times(2)).broadcast(anyString());
    }

    @Test
    void settlesNextDayAndReportsPreviousList() throws Exception {
        trigger();
        now("2026-12-15T22:07");
        BigDecimal open = price("2330", TUESDAY, 1, 1).close();
        doReturn(Optional.of(List.of(new OutcomeJudge.MinuteBar(LocalTime.of(9, 5), open.add(TWO),
                open.subtract(TWO))))).when(yahoo).fetch(eq("2330"), eq(Exchange.TWSE), eq(TUESDAY));
        trigger();

        List<ScreenerStore.Prediction> monday = store.predictions(MONDAY);
        assertThat(monday).extracting(ScreenerStore.Prediction::status).containsExactly("MISSED", "PENDING");
        // 沒有分鐘線的先計入日線比例；對照組兩個方向的樣本都是 2 檔合格股票
        assertThat(store.controls(null, null)).extracting(ScreenerStore.Control::controlSample,
                ScreenerStore.Control::selectedSample).containsOnly(org.assertj.core.groups.Tuple.tuple(2, 1));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(telegram, times(2)).broadcast(text.capture());
        assertThat(text.getValue()).contains("【前次預測結果】資料日期 2026-12-14", "2330 名稱2330：未達",
                "6488 名稱6488：等待結果", ScreenerTexts.DISCLAIMER);

        // 結果日 12/15 之後的第 5 個交易日是 12/22，當天再試一次仍沒有才定案
        for (LocalDate date = TUESDAY.plusDays(1); date.isBefore(LocalDate.of(2026, 12, 22)); date = date.plusDays(1)) {
            if (TwDates.isWeekday(date)) {
                now(date + "T22:07");
                trigger();
                assertThat(store.predictions(MONDAY).get(1).status()).as(date.toString()).isEqualTo("PENDING");
            }
        }
        now("2026-12-22T22:07");
        trigger();
        ScreenerStore.Prediction last = store.predictions(MONDAY).get(1);
        assertThat(last.outcome().reason()).isEqualTo(OutcomeJudge.Reason.MINUTE_DATA_MISSING);
        assertThat(store.predictions(MONDAY).get(0)).isEqualTo(monday.get(0));
    }

    @Test
    void controlIncludesEveryEligibleStockWithItsOwnTarget() throws Exception {
        trigger();
        now("2026-12-15T22:07");
        // 結果日只有 2330 大漲，所以偏多對照組是 2 檔中 1 檔碰到，偏空兩檔都沒碰到
        doAnswer(call -> {
            MarketRows.Price p = price("2330", TUESDAY, 1, 1_000_000);
            return List.of(new MarketRows.Price(p.code(), p.name(), p.open(), p.open().multiply(TWO), p.low(),
                    p.close(), p.volume(), p.turnover()), price("1101", TUESDAY, 0, 1_000));
        }).when(client).prices(eq(Exchange.TWSE), eq(TUESDAY), any());
        trigger();
        assertThat(store.controls(null, null)).containsExactlyInAnyOrder(
                new ScreenerStore.Control(MONDAY, Direction.LONG, "v1", TUESDAY, 2, 1, 1, 1),
                new ScreenerStore.Control(MONDAY, Direction.SHORT, "v1", TUESDAY, 2, 0, 1, 0));
    }

    @Test
    void onlyOneRunAndTakesOverAfterHeartbeatStops() throws Exception {
        assertThat(locks.tryLock(JobLockStore.SCREENER, "other", java.time.Duration.ofMinutes(10))).isTrue();
        ScreenerRunStore.Run other = runStore.create(MONDAY, Instant.now(clock));
        locks.announce(JobLockStore.SCREENER, "other", other.id());
        ScreenerRunService.Trigger blocked = runService.trigger();
        assertThat(blocked.active()).isTrue();
        assertThat(blocked.run().id()).isEqualTo(other.id());

        jdbc.update("UPDATE screener_lock SET heartbeat_at = ?", ScreenerStore.utc(Instant.now().minusSeconds(601)));
        ScreenerRunStore.Run taken = trigger();
        assertThat(taken.id()).isNotEqualTo(other.id());
        assertThat(taken.status()).isEqualTo(ScreenerRunStore.Status.COMPLETED);
        assertThat(runStore.find(other.id()).orElseThrow().status()).isEqualTo(ScreenerRunStore.Status.FAILED);
        assertThat(locks.heartbeat(JobLockStore.SCREENER, "other")).as("舊的工作要發現自己已經失去執行權").isFalse();
    }

    /** 004 BE12：鎖已經換人、但還沒公布新的執行編號時，不能回傳中斷那次的編號。 */
    @Test
    void concurrentTriggerAfterInterruptionGetsTheNewRun() throws Exception {
        ScreenerRunStore.Run interrupted = runStore.create(MONDAY, Instant.now(clock));
        assertThat(locks.tryLock(JobLockStore.SCREENER, "newcomer", java.time.Duration.ofMinutes(10))).isTrue();

        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var second = executor.submit(() -> runService.trigger());
            Thread.sleep(500);
            assertThat(second.isDone()).as("新的編號還沒公布，要等待").isFalse();
            runStore.closeInterrupted(Instant.now(clock));
            ScreenerRunStore.Run fresh = runStore.create(MONDAY, Instant.now(clock));
            locks.announce(JobLockStore.SCREENER, "newcomer", fresh.id());
            assertThat(second.get(5, java.util.concurrent.TimeUnit.SECONDS).run().id()).isEqualTo(fresh.id())
                    .isNotEqualTo(interrupted.id());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void apiResponsesFollowContract() throws Exception {
        mvc.perform(get("/api/screener/signals")).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataDate").value((Object) null)).andExpect(jsonPath("$.long", hasSize(0)))
                .andExpect(jsonPath("$.lastRun").value((Object) null));
        mvc.perform(post("/api/screener/runs")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(post("/api/screener/runs").header("Authorization", "Bearer wrong"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/screener/runs/abc")).andExpect(status().isUnauthorized());
        assertThat(runStore.latest()).as("沒有憑證時不執行任何工作").isEmpty();

        ScreenerRunStore.Run run = trigger();
        mvc.perform(get("/api/screener/runs/" + run.id()).header("Authorization", TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.notification").value("SENT"))
                .andExpect(jsonPath("$.startedAt").value("2026-12-14T22:07:00+08:00"));
        mvc.perform(post("/api/screener/runs").header("Authorization", TOKEN)).andExpect(status().isOk());
        mvc.perform(get("/api/screener/runs/999999").header("Authorization", TOKEN)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RUN_NOT_FOUND"));
        mvc.perform(get("/api/screener/signals")).andExpect(jsonPath("$.scannedCount").value(3))
                .andExpect(jsonPath("$.scannedByMarket.TWSE").value(2))
                .andExpect(jsonPath("$.long[0].exchange").value("TWSE"))
                .andExpect(jsonPath("$.long[0].dimensions", hasSize(4)))
                .andExpect(jsonPath("$.short[0].code").value("6488"))
                .andExpect(jsonPath("$.disclaimer").value(ScreenerTexts.DISCLAIMER));
        mvc.perform(get("/api/screener/signals").param("date", "2026-12-11")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SIGNALS_NOT_FOUND"));
        for (String bad : List.of("/signals?date=1214", "/predictions?direction=UP", "/predictions?size=101",
                "/predictions?page=-1", "/performance?direction=x")) {
            mvc.perform(get("/api/screener" + bad)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        }
        mvc.perform(get("/api/screener/predictions").param("direction", "SHORT"))
                .andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].targetPrice").value((Object) null));
        mvc.perform(get("/api/screener/performance")).andExpect(jsonPath("$.summary.pending").value(2))
                .andExpect(jsonPath("$.daily", hasSize(2))).andExpect(jsonPath("$.strategyVersions[0]").value("v1"));
    }
}
