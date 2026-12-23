package tw.justin.stockwash.strategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.job.JobLockStore;
import tw.justin.stockwash.macro.MacroIngestionService;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.market.MarketDataClient;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.market.MarketRows;
import tw.justin.stockwash.market.MarketSource;
import tw.justin.stockwash.market.SourceException;
import tw.justin.stockwash.market.TwDates;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.screener.ScreenerDtos;
import tw.justin.stockwash.screener.ScreenerQueryService;
import tw.justin.stockwash.screener.ScreenerRunService;
import tw.justin.stockwash.screener.ScreenerRunStore;
import tw.justin.stockwash.screener.ScreenerStore;
import tw.justin.stockwash.screener.YahooMinuteClient;
import tw.justin.stockwash.smartorder.TelegramNotifierService;
import tw.justin.stockwash.smartorder.TelegramNotifierService.Delivery;
import tw.justin.stockwash.strategy.StrategyStore.Source;
import tw.justin.stockwash.strategy.TuningRunStore.Decision;
import tw.justin.stockwash.strategy.TuningRunStore.Status;
import tw.justin.stockwash.strategy.TuningRunStore.Subject;

/** 每日選股加上每週調整的整條流程。股價是固定種子的隨機走勢，只有外部來源是假的。 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:strategy;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false", "stockwash.my-strategy.data-sync-enabled=false", "stockwash.screener.trigger-token=test-trigger",
        "stockwash.strategy.admin-token=" + StrategyFlowTest.ADMIN_TOKEN, "stockwash.strategy.backtest-days=20",
        "stockwash.strategy.validation-days=8", "stockwash.strategy.min-tuning-trades=10",
        "stockwash.strategy.min-validation-trades=5" })
@AutoConfigureMockMvc
class StrategyFlowTest {

    static final String ADMIN_TOKEN = "test-admin-token-with-32-characters";
    private static final String ADMIN = "Bearer " + ADMIN_TOKEN;
    private static final String TRIGGER = "Bearer test-trigger";
    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 14);
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);
    private static final int STOCKS = 40;
    private static final Offset<Double> TINY = Offset.offset(1e-9);
    /** 用這個種子產生的走勢，剛好有候選通過四個條件。 */
    private static final long ADOPTING_SEED = 2;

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
    @MockitoSpyBean
    private MarketDataStore marketData;
    @MockitoSpyBean
    private ScreenerQueryService performance;

    @Autowired
    private ScreenerRunService screener;
    @Autowired
    private ScreenerRunStore screenerRuns;
    @Autowired
    private ScreenerStore screenerStore;
    @Autowired
    private TuningRunService tuning;
    @Autowired
    private TuningRunStore runs;
    @Autowired
    private StrategyStore strategies;
    @Autowired
    private StrategyService service;
    @Autowired
    private StrategyRollback rollback;
    @Autowired
    private JobLockStore locks;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mvc;

    private final Map<String, Map<LocalDate, MarketRows.Price>> prices = new HashMap<>();
    private long seed;

    @BeforeEach
    void setUp() throws Exception {
        clearStrategies();
        for (String table : List.of("screener_control", "screener_outcome", "screener_prediction", "screener_day",
                "screener_run", "market_data_day", "stock_listing", "price_history", "chip_metric",
                "fundamental_metric", "market_chip_summary")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("UPDATE strategy_setting SET auto_update_enabled = TRUE");
        jdbc.update("UPDATE screener_lock SET owner = NULL, run_id = NULL, heartbeat_at = NULL");
        prices.clear();
        doReturn(ClockConfig.TAIPEI).when(clock).getZone();
        doAnswer(call -> codes(call.getArgument(0)).map(code -> price(code, call.getArgument(1))).toList())
                .when(client).prices(any(), any(), any());
        doAnswer(call -> codes(call.getArgument(0)).map(code -> institutional(code, call.getArgument(1))).toList())
                .when(client).institutional(any(), any(), any(), any());
        doAnswer(call -> codes(call.getArgument(0)).map(code -> new MarketRows.Margin(code, 100L, 0L, 1L, 0L))
                .toList()).when(client).margin(any(), any(), any(), any());
        doAnswer(call -> codes(call.getArgument(0)).map(code -> new MarketRows.Valuation(code, null, null, null))
                .toList()).when(client).valuations(any(), any(), any());
        doAnswer(call -> codes(call.getArgument(0)).map(code -> new MarketRows.Revenue(code, "11511", 1L,
                BigDecimal.ZERO, BigDecimal.ZERO)).toList()).when(client).revenues(any(), any());
        doReturn(List.of()).when(macro).refresh();
        doReturn(Delivery.SENT).when(telegram).broadcast(anyString());
        doReturn(Optional.empty()).when(yahoo).fetch(anyString(), any(), any());
    }

    private void clearStrategies() {
        for (String table : List.of("strategy_trade", "strategy_check", "strategy_backtest", "strategy_run")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM strategy_activation WHERE source <> 'INITIAL'");
        jdbc.update("DELETE FROM strategy_version WHERE version <> 'v1'");
    }

    private void now(String taipei) {
        doReturn(LocalDateTime.parse(taipei).atZone(ClockConfig.TAIPEI).toInstant()).when(clock).instant();
    }

    // ---------------------------------------------------------------- 假資料 ----

    private static Stream<String> codes(Exchange exchange) {
        return IntStream.range(0, STOCKS).filter(i -> (i % 2 == 0) == (exchange == Exchange.TWSE))
                .mapToObj(i -> String.valueOf(2000 + i));
    }

    private MarketRows.Price price(String code, LocalDate date) {
        return prices.computeIfAbsent(code, this::series).get(date);
    }

    private Map<LocalDate, MarketRows.Price> series(String code) {
        Random random = new Random(seed * 1_000_003 + Integer.parseInt(code));
        Map<LocalDate, MarketRows.Price> result = new HashMap<>();
        double close = 100;
        double drift = 0;
        for (LocalDate date = LocalDate.of(2025, 12, 1); date.getYear() < 2027; date = date.plusDays(1)) {
            if (!TwDates.isWeekday(date)) {
                continue;
            }
            drift = drift * 0.9 + random.nextGaussian() * 0.004;
            double open = close * (1 + random.nextGaussian() * 0.004);
            close = Math.max(10, open * (1 + drift + random.nextGaussian() * 0.012));
            double high = Math.max(open, close) * (1 + random.nextDouble() * 0.012);
            double low = Math.min(open, close) * (1 - random.nextDouble() * 0.012);
            result.put(date, row(code, open, high, low, close));
        }
        return result;
    }

    private static MarketRows.Price row(String code, double open, double high, double low, double close) {
        BigDecimal c = money(close);
        return new MarketRows.Price(code, "名稱" + code, money(open), money(high), money(low), c, 10_000_000L,
                c.longValue() * 10_000_000L);
    }

    private static BigDecimal money(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }

    private MarketRows.Institutional institutional(String code, LocalDate date) {
        long net = new Random(seed * 31 + date.toEpochDay() * 7919 + Integer.parseInt(code)).nextInt(-90_000, 90_000);
        return new MarketRows.Institutional(code, net, 0L, 0L, net);
    }

    // ---------------------------------------------------------------- 執行 ----

    private void screen(LocalDate date) throws InterruptedException {
        now(date + "T22:07");
        long id = screener.trigger().run().id();
        awaitUnlocked(JobLockStore.SCREENER);
        assertThat(screenerRuns.find(id).orElseThrow().status()).isEqualTo(ScreenerRunStore.Status.COMPLETED);
    }

    private TuningRunStore.Run tune(String taipei) throws InterruptedException {
        now(taipei);
        TuningRunService.Trigger trigger = tuning.trigger().orElseThrow();
        awaitUnlocked(JobLockStore.TUNING);
        return runs.find(trigger.run().id()).orElseThrow();
    }

    private void awaitUnlocked(int lock) throws InterruptedException {
        for (int i = 0; i < 1200; i++) {
            if (jdbc.queryForObject("SELECT owner FROM screener_lock WHERE id = ?", String.class, lock) == null) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("60 秒內沒有結束");
    }

    private void prepare(long seed) throws InterruptedException {
        this.seed = seed;
        screen(MONDAY);
        screen(TUESDAY);
        clearInvocations(telegram);
    }

    private List<Trade> trades(long runId, Subject subject) {
        return runs.trades(runId, new TuningRunStore.TradeFilter(subject, null), 0, 1000).stream()
                .map(TuningRunStore.StoredTrade::trade).toList();
    }

    // ---------------------------------------------------------------- 回測 ----

    /** 同一天、相同輸入，每日選股和回測要選出完全相同的股票。 */
    @Test
    void backtestSelectsTheSameStocksAsDailyScreener() throws Exception {
        prepare(1);
        TuningRunStore.Run run = tune("2026-12-16T10:00");
        assertThat(run.status()).as(run.message()).isEqualTo(Status.COMPLETED);
        assertThat(run.dataDate()).isEqualTo(TUESDAY);

        List<ScreenerStore.Prediction> selected = screenerStore.predictions(MONDAY);
        assertThat(selected).hasSizeGreaterThan(5);
        assertThat(trades(run.id(), Subject.CURRENT)).filteredOn(t -> t.dataDate().equals(MONDAY))
                .extracting(Trade::direction, Trade::rank, Trade::code, Trade::shortScore, Trade::midScore)
                .containsExactlyElementsOf(selected.stream()
                        .map(p -> tuple(p.direction(), p.rank(), p.code(), p.shortScore(), p.midScore())).toList());
    }

    /** 用逐筆明細和原始日線重新計算，不使用回測的程式。 */
    @Test
    void statsMatchIndependentCalculation() throws Exception {
        prepare(1);
        TuningRunStore.Run run = tune("2026-12-16T10:00");
        BacktestStats full = runs.backtests(run.id(), Subject.CURRENT).get(BacktestCalendar.Period.FULL);
        List<Trade> trades = trades(run.id(), Subject.CURRENT);
        assertThat(full.trades()).isEqualTo(trades.size()).isGreaterThan(50);

        double sum = 0;
        int success = 0;
        Map<LocalDate, List<Double>> byDay = new TreeMap<>();
        for (Trade t : trades) {
            MarketRows.Price p = price(t.code(), t.outcomeDate());
            int sign = t.direction() == Direction.LONG ? 1 : -1;
            double open = p.open().doubleValue();
            double target = t.result().target().doubleValue();
            double stop = t.result().stop().doubleValue();
            assertThat(target).isCloseTo(open * (1 + sign * t.expectedMovePct().doubleValue() / 100),
                    Offset.offset(1e-4));
            assertThat(stop).isCloseTo(2 * open - target, Offset.offset(2e-4));
            boolean hitStop = sign > 0 ? p.low().doubleValue() <= stop : p.high().doubleValue() >= stop;
            boolean hitTarget = sign > 0 ? p.high().doubleValue() >= target : p.low().doubleValue() <= target;
            double exit = hitStop ? stop : hitTarget ? target : p.close().doubleValue();
            double net = sign * (exit - open) / open * 100 - 0.585;
            assertThat(t.result().netReturnPct().doubleValue()).isCloseTo(net, TINY);
            success += !hitStop && hitTarget ? 1 : 0;
            sum += net;
            byDay.computeIfAbsent(t.dataDate(), key -> new ArrayList<>()).add(net);
        }
        double value = 1;
        double peak = 1;
        double drawdown = 0;
        for (List<Double> day : byDay.values()) {
            value *= 1 + day.stream().mapToDouble(d -> d).average().orElseThrow() / 100;
            peak = Math.max(peak, value);
            drawdown = Math.max(drawdown, (peak - value) / peak * 100);
        }
        assertThat(full.success()).isEqualTo(success);
        assertThat(full.avgNetReturnPct().doubleValue()).isCloseTo(sum / trades.size(), TINY);
        assertThat(full.maxDrawdownPct().doubleValue()).isCloseTo(drawdown, TINY);
        assertThat(full.lastOutcomeDate()).isEqualTo(TUESDAY);
    }

    /** 選股日之後才加入的資料，再極端也不能改變已經算過的日子。 */
    @Test
    void laterDataNeverChangesEarlierDays() throws Exception {
        service.setAutoUpdate(false);
        prepare(2);
        List<Trade> before = trades(tune("2026-12-16T10:00").id(), Subject.CURRENT);
        codes(Exchange.TWSE).forEach(code -> {
            double close = price(code, TUESDAY).close().doubleValue();
            prices.get(code).put(WEDNESDAY, row(code, close * 5, close * 9, close, close * 8));
        });
        screen(WEDNESDAY);
        TuningRunStore.Run later = tune("2026-12-17T10:00");
        assertThat(later.dataDate()).isEqualTo(WEDNESDAY);
        List<Trade> after = trades(later.id(), Subject.CURRENT);
        LocalDate from = after.get(0).dataDate();
        List<Trade> overlap = before.stream().filter(t -> !t.dataDate().isBefore(from)).toList();
        assertThat(overlap).hasSizeGreaterThan(50);
        assertThat(after.stream().filter(t -> !t.dataDate().isAfter(MONDAY)).toList()).isEqualTo(overlap);
    }

    // ---------------------------------------------------------------- 更換與退回 ----

    @Test
    void adoptsNotifiesOnceAndRollsBack() throws Exception {
        prepare(ADOPTING_SEED);
        TuningRunStore.Run run = tune("2026-12-16T10:00");
        assertThat(run.decision()).isEqualTo(Decision.ADOPTED);
        assertThat(run.adoptedVersion()).isEqualTo("v2");
        assertActive("v2", Source.AUTO_ADOPT);
        assertThat(strategies.active().previousVersion()).isEqualTo("v1");
        assertThat(strategies.version("v2").orElseThrow().params()).isEqualTo(run.candidate())
                .isNotEqualTo(StrategyParams.V1);
        assertThat(runs.checks(run.id())).hasSize(4).allMatch(AdoptionRule.Check::passed);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(telegram, times(1)).broadcast(text.capture());
        assertThat(text.getValue()).contains("v1 → v2", run.candidateChange(), "最大回撤", "對照組");

        // 同一資料日再觸發：目前版本已經改變也不重跑
        TuningRunService.Trigger again = tuning.trigger().orElseThrow();
        assertThat(again.active()).isFalse();
        assertThat(again.run().id()).isEqualTo(run.id());
        verify(telegram, times(1)).broadcast(anyString());

        screen(WEDNESDAY);
        assertThat(screenerStore.day(WEDNESDAY).orElseThrow().strategyVersion()).isEqualTo("v2");
        assertThat(screenerStore.day(TUESDAY).orElseThrow().strategyVersion()).isEqualTo("v1");
        mvc.perform(get("/api/strategy")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeVersion").value("v2"))
                .andExpect(jsonPath("$.versions[0].version").value("v2"))
                .andExpect(jsonPath("$.versions[0].backtest.runId").value(run.id()))
                .andExpect(jsonPath("$.versions[0].live.pending").value(screenerStore.predictions(WEDNESDAY).size()))
                .andExpect(jsonPath("$.versions[1].activations[0].source").value("INITIAL"))
                .andExpect(jsonPath("$.versions[1].activations[0].deactivatedAt").value("2026-12-16T10:00:00+08:00"))
                .andExpect(jsonPath("$.versions[1].backtest.validation.signalDays").value(8));

        // 實際結果和對照組相等不退回；關閉自動更換時也不退回
        clearInvocations(telegram);
        liveResult("40");
        rollback.check();
        assertActive("v2", Source.AUTO_ADOPT);
        liveResult("39.9");
        service.setAutoUpdate(false);
        rollback.check();
        assertActive("v2", Source.AUTO_ADOPT);
        service.setAutoUpdate(true);

        // 每日選股會先檢查退回，當天的清單就用退回後的版本，並且另外推播一則
        LocalDate thursday = WEDNESDAY.plusDays(1);
        screen(thursday);
        assertActive("v1", Source.AUTO_ROLLBACK);
        assertThat(screenerStore.day(thursday).orElseThrow().strategyVersion()).isEqualTo("v1");
        text = ArgumentCaptor.forClass(String.class);
        verify(telegram, times(2)).broadcast(text.capture());
        assertThat(text.getAllValues()).filteredOn(t -> t.contains("v2 → v1")).singleElement().asString()
                .contains("筆數：50", "39.90%", "40.00%");
        assertThat(strategies.unsentNotifications()).isEmpty();

        rollback.check();
        assertThat(strategies.activations()).as("退回後的版本不再自動退回").hasSize(3);
        service.activate("v2");
        rollback.check();
        assertActive("v2", Source.MANUAL);
    }

    @Test
    void keepsCurrentVersionWhenChangedDuringTheRun() throws Exception {
        prepare(ADOPTING_SEED);
        assertThat(tuneWhile(() -> service.setAutoUpdate(false)).decision()).isEqualTo(Decision.KEPT_AUTO_UPDATE_OFF);
        assertActive("v1", Source.INITIAL);

        clearStrategies();
        service.setAutoUpdate(true);
        assertThat(tuneWhile(() -> {
            strategies.addVersion("v1", "測試", new StrategyParams(4, 1, 1, new BigDecimal("0.2"),
                    new BigDecimal("0.45")), Instant.now(clock));
            service.activate("v2");
            service.activate("v1"); // 換回原本的版本也算途中變更
        }).decision()).isEqualTo(Decision.KEPT_CHANGED_DURING_RUN);
        assertActive("v1", Source.MANUAL);
        verify(telegram, never()).broadcast(anyString());
    }

    private void assertActive(String version, Source source) {
        assertThat(strategies.active()).extracting(StrategyStore.Activation::version,
                StrategyStore.Activation::source).containsExactly(version, source);
    }

    /** 選出的股票 50 筆，對照組 40%。 */
    private void liveResult(String rate) {
        doReturn(new ScreenerDtos.Stats(0, 0, 0, 0, 0, null, null, new BigDecimal(rate), new BigDecimal("40"), 50,
                1000)).when(performance).summarySince(any(), any());
    }

    /** 執行到讀取回測資料之前，先做 change。 */
    private TuningRunStore.Run tuneWhile(Runnable change) throws Exception {
        boolean[] done = new boolean[1];
        doAnswer(call -> {
            if (!done[0]) {
                done[0] = true;
                change.run();
            }
            return call.callRealMethod();
        }).when(marketData).tradingDays(any(), anyInt());
        TuningRunStore.Run run = tune("2026-12-16T10:00");
        assertThat(done[0]).isTrue();
        return run;
    }

    @Test
    void yieldsToTheDailyScreener() throws Exception {
        prepare(1);
        now("2026-12-16T22:07");
        mvc.perform(auth(post("/api/strategy/tuning-runs"), TRIGGER)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SCREENER_PRIORITY"));
        now("2026-12-16T10:00");
        Duration stale = Duration.ofMinutes(10);
        assertThat(locks.tryLock(JobLockStore.SCREENER, "daily", stale)).isTrue();
        assertThat(tuning.trigger()).as("每日選股正在執行").isEmpty();
        locks.unlock(JobLockStore.SCREENER, "daily");

        // 執行到一半，每日選股開始
        TuningRunStore.Run stopped = tuneWhile(() -> assertThat(locks.tryLock(JobLockStore.SCREENER, "daily", stale))
                .as("每日選股不必等調整工作").isTrue());
        assertThat(stopped.status()).isEqualTo(Status.INTERRUPTED);
        assertThat(stopped.decision()).isNull();
        assertActive("v1", Source.INITIAL);

        locks.unlock(JobLockStore.SCREENER, "daily");
        TuningRunStore.Run next = tune("2026-12-16T10:05");
        assertThat(next.id()).isNotEqualTo(stopped.id());
        assertThat(next.status()).isEqualTo(Status.COMPLETED);
    }

    /** run-job.sh 依訊息開頭判斷是來源的問題，稍後會再觸發，並從已補好的歷史繼續。 */
    @Test
    void sourceFailureCanBeRetriggered() throws Exception {
        prepare(1);
        doThrow(new SourceException(MarketSource.TPEX_PRICE, SourceException.Kind.FAILED, "逾時")).when(client)
                .prices(eq(Exchange.TPEX), any(), any());
        TuningRunStore.Run failed = tune("2026-12-16T10:00");
        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(failed.message()).startsWith("來源 TPEX_PRICE ");

        doAnswer(call -> codes(Exchange.TPEX).map(code -> price(code, call.getArgument(1))).toList()).when(client)
                .prices(eq(Exchange.TPEX), any(), any());
        TuningRunStore.Run next = tune("2026-12-16T10:05");
        assertThat(next.id()).isNotEqualTo(failed.id());
        assertThat(next.status()).isEqualTo(Status.COMPLETED);
    }

    // ---------------------------------------------------------------- API ----

    private static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request, String authorization) {
        request.contentType("application/json");
        return authorization == null ? request : request.header(HttpHeaders.AUTHORIZATION, authorization);
    }

    @Test
    void adminAndTriggerTokensAreSeparate() throws Exception {
        now("2026-12-16T10:00");
        for (String wrong : new String[] { null, "Bearer wrong", TRIGGER }) {
            mvc.perform(auth(post("/api/strategy/active").content("{\"version\":\"v1\"}"), wrong))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
            mvc.perform(auth(post("/api/strategy/auto-update").content("{\"enabled\":false}"), wrong))
                    .andExpect(status().isUnauthorized());
        }
        for (MockHttpServletRequestBuilder request : List.of(post("/api/strategy/tuning-runs"),
                get("/api/strategy/tuning-runs/1"), get("/api/strategy/tuning-runs/1/trades"))) {
            mvc.perform(auth(request, ADMIN)).andExpect(status().isUnauthorized());
        }
        assertThat(strategies.autoUpdateEnabled()).isTrue();
        assertThat(runs.latest(50)).isEmpty();

        mvc.perform(auth(post("/api/strategy/auto-update").content("{\"enabled\":false}"), ADMIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.autoUpdateEnabled").value(false));
        mvc.perform(auth(post("/api/strategy/active").content("{\"version\":\"v1\"}"), ADMIN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versions[0].activations", hasSize(1)));
        mvc.perform(auth(post("/api/strategy/active").content("{\"version\":\"v9\"}"), ADMIN))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VERSION_NOT_FOUND"));
        for (String bad : List.of("", "{", "{}", "{\"enabled\":\"true\"}", "[]", "null")) {
            mvc.perform(auth(post("/api/strategy/auto-update").content(bad), ADMIN))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        }
    }

    @Test
    void runAndTradesFollowContract() throws Exception {
        mvc.perform(get("/api/strategy/tuning-runs")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        TuningRunStore.Run empty = tune("2026-12-12T14:17");
        assertThat(empty.decision()).as("還沒有任何完整資料").isEqualTo(Decision.INSUFFICIENT_DATA);
        assertThat(empty.dataDate()).isNull();
        mvc.perform(auth(get("/api/strategy/tuning-runs/" + empty.id() + "/trades"), TRIGGER))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TRADES_NOT_FOUND"));

        prepare(1);
        TuningRunStore.Run run = tune("2026-12-16T10:00");
        String path = "/api/strategy/tuning-runs/" + run.id();
        mvc.perform(auth(get(path), TRIGGER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.costPct").value(0.585))
                .andExpect(jsonPath("$.settings.requiredDays").doesNotExist())
                .andExpect(jsonPath("$.candidatesTested").value(10))
                .andExpect(jsonPath("$.current.version").value("v1"))
                .andExpect(jsonPath("$.current.tuning.signalDays").value(11))
                .andExpect(jsonPath("$.current.full.signalDays").value(20))
                .andExpect(jsonPath("$.startedAt").value("2026-12-16T10:00:00+08:00"));
        mvc.perform(auth(get(path + "/trades").param("subject", "CURRENT").param("dataDate", "2026-12-14")
                .param("size", "3"), TRIGGER)).andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].rank").value(1))
                .andExpect(jsonPath("$.items[0].outcomeDate").value("2026-12-15"));
        mvc.perform(auth(get(path + "/trades").param("size", "1001"), TRIGGER)).andExpect(status().isBadRequest());
        mvc.perform(auth(get("/api/strategy/tuning-runs/999999"), TRIGGER)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RUN_NOT_FOUND"));
        mvc.perform(get("/api/strategy/tuning-runs").param("limit", "51")).andExpect(status().isBadRequest());
    }

    /** 前端在 GitHub Pages，帶憑證或 JSON 的請求都會先送預檢。 */
    @Test
    void preflightAllowsEveryMethodTheFrontendUses() throws Exception {
        for (String[] call : new String[][] { { "GET", "/api/strategy" }, { "GET", "/api/screener/signals" },
                { "POST", "/api/strategy/active" }, { "POST", "/api/strategy/auto-update" },
                { "POST", "/api/symbols" }, { "DELETE", "/api/symbols/TW/2330" },
                { "POST", "/api/smart-order/rules" }, { "PUT", "/api/smart-order/rules/1" },
                { "DELETE", "/api/smart-order/rules/1" } }) {
            mvc.perform(options(call[1]).header(HttpHeaders.ORIGIN, "http://localhost:5173")
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, call[0])
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString(call[0])))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
                            containsStringIgnoringCase("authorization")));
        }
    }

    /** 005：改名前存進資料庫的「進榜門檻」，讀出時換成「入選最低分數」，不改寫資料。 */
    @Test
    void legacyThresholdNameIsRenamedWhenRead() {
        strategies.addVersion("v1", "進榜門檻 0.30 → 0.35", StrategyParams.V1, Instant.parse("2026-12-20T00:00:00Z"));
        assertThat(strategies.versions()).extracting(StrategyStore.Version::changeSummary)
                .contains("入選最低分數 0.30 → 0.35").doesNotContain("進榜門檻 0.30 → 0.35");
        assertThat(jdbc.queryForObject("SELECT change_summary FROM strategy_version WHERE version = 'v2'",
                String.class)).isEqualTo("進榜門檻 0.30 → 0.35");

        TuningRunStore.Run run = runs.create(LocalDate.of(2026, 12, 19), "v1",
                new TuningSettings(250, 60, 300, 100, new BigDecimal("0.585")), Instant.parse("2026-12-20T00:00:00Z"));
        jdbc.update("UPDATE strategy_run SET candidate_change = ? WHERE id = ?", "RSI 權重 2 → 3、進榜門檻 0.30 → 0.25",
                run.id());
        assertThat(runs.find(run.id()).orElseThrow().candidateChange()).isEqualTo("RSI 權重 2 → 3、入選最低分數 0.30 → 0.25");
    }
}
