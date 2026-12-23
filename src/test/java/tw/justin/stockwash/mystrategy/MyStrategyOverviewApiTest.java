package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tw.justin.stockwash.market.EventReportClient;
import tw.justin.stockwash.market.EventReportClient.Report;
import tw.justin.stockwash.market.Exchange;

/** 007-3 的 API：今天的選股（BE11）、範本匯入與先算好的結果（BE12、BE13）。試算天數縮小成 3 天。 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:overviewapi;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false", "stockwash.my-strategy.data-sync-enabled=false",
        "stockwash.my-strategy.trial-days=3",
        "stockwash.strategy.admin-token=" + MyStrategyOverviewApiTest.ADMIN,
        "stockwash.screener.trigger-token=trigger-token-for-overview-test-000000",
        "stockwash.my-strategy.cache-dir=${java.io.tmpdir}/stockwash-overview-api-test" })
@AutoConfigureMockMvc
class MyStrategyOverviewApiTest {

    static final String ADMIN = "admin-token-for-overview-test-0123456789";
    private static final LocalDate D0 = LocalDate.of(2026, 12, 14);

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    SnapshotStore snapshots;
    @Autowired
    CorporateEventStore events;
    @Autowired
    TrialData data;
    @Autowired
    PicksService picks;
    @Autowired
    TemplateService templates;
    @MockitoBean
    EventReportClient client;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    TrialService trials;

    @BeforeEach
    void seed() {
        data.release();
        picks.forget();
        templates.forget();
        jdbc.update("UPDATE screener_lock SET owner = NULL, heartbeat_at = NULL");
        jdbc.update("DELETE FROM strategy_snapshot");
        jdbc.update("DELETE FROM index_price_history WHERE index_code = 'TAIEX_TR'");
        jdbc.update("DELETE FROM corporate_event_progress");
        jdbc.update("DELETE FROM my_strategy_template");
        jdbc.update("DELETE FROM my_strategy_template_result");
        jdbc.update("DELETE FROM my_strategy_template_state");
        jdbc.update("DELETE FROM stock_listing WHERE code IN ('T1', 'T2', 'T3')");
        jdbc.update("INSERT INTO stock_listing (code, name, exchange, seen_date) VALUES ('T1', '測試多', 'TWSE', ?)", D0);
        jdbc.update("INSERT INTO stock_listing (code, name, exchange, seen_date) VALUES ('T2', '測試空', 'TPEX', ?)", D0);
        String[] closes = { "100", "102", "104", "106" };
        for (int i = 0; i < closes.length; i++) {
            LocalDate d = D0.plusDays(i);
            BigDecimal c = new BigDecimal(closes[i]);
            double[] rsi = DailySnapshot.noValues();
            rsi[SnapshotValue.RSI14.ordinal()] = 65.5;
            snapshots.save(new DailySnapshot(d, List.of(
                    new DailySnapshot.Stock("T1", true, 1, 1, 1, 1, BigDecimal.ONE, BigDecimal.ZERO,
                            new BigDecimal("2.000000000000"), rsi),
                    new DailySnapshot.Stock("T2", true, -1, -1, -1, -1, BigDecimal.ONE.negate(), BigDecimal.ZERO,
                            new BigDecimal("2.000000000000"), DailySnapshot.noValues()),
                    new DailySnapshot.Stock("T3", false, 1, 1, 1, 1, BigDecimal.ONE, BigDecimal.ZERO,
                            new BigDecimal("2.000000000000"), DailySnapshot.noValues())),
                    List.of(new DailySnapshot.Bar("T1", c, c, c, c), new DailySnapshot.Bar("T2", c, c, c, c),
                            new DailySnapshot.Bar("T3", c, c, c, c))));
            jdbc.update("INSERT INTO index_price_history (index_code, trade_date, close_price, fetched_at) "
                    + "VALUES ('TAIEX_TR', ?, ?, CURRENT_TIMESTAMP)", d, new BigDecimal(1000 + i * 10));
        }
        for (Report report : Report.values()) {
            for (Exchange exchange : Exchange.values()) {
                if (report.supports(exchange)) {
                    events.markFetched(CorporateEventSync.progressKey(report, exchange), D0.plusDays(3));
                }
            }
        }
    }

    static String strategy(String direction, String conditions) {
        return "{\"score\":" + TrialInputTest.SCORE + ",\"direction\":\"" + direction + "\",\"conditions\":" + conditions
                + ",\"exit\":" + TrialInputTest.EXIT + ",\"allocation\":" + TrialInputTest.EQUAL + TrialInputTest.TAIL
                + "}";
    }

    private static String template(String id, String direction) {
        return "{\"id\":\"" + id + "\",\"name\":\"短線動能\",\"tagline\":\"跟著短期強勢股\",\"horizon\":\"SHORT\","
                + "\"strategy\":" + strategy(direction, TrialInputTest.NO_CONDITIONS)
                + ",\"validation\":{\"from\":\"2024-01-02\",\"to\":\"2025-12-04\",\"summary\":\"驗證期扣除成本後贏過大盤\"}}";
    }

    private ResultActions postPicks(String body) throws Exception {
        return mvc.perform(post("/api/my-strategy/picks").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions postTemplates(String body, String token) throws Exception {
        var request = post("/api/my-strategy/templates").contentType(MediaType.APPLICATION_JSON).content(body);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(request);
    }

    // ---------------------------------------------------------------- picks ----

    @Test
    void picksUseTheLatestSnapshot() throws Exception {
        String rsi = "{\"logic\":\"AND\",\"items\":[{\"indicatorKey\":\"RSI14\",\"operator\":\"GT\",\"value\":10}]}";
        postPicks("{\"strategy\":" + strategy("BOTH", TrialInputTest.NO_CONDITIONS) + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.dataDate").value("2026-12-17")).andExpect(jsonPath("$.eligibleCount").value(2))
                .andExpect(jsonPath("$.long.length()").value(1)).andExpect(jsonPath("$.long[0].rank").value(1))
                .andExpect(jsonPath("$.long[0].code").value("T1")).andExpect(jsonPath("$.long[0].name").value("測試多"))
                .andExpect(jsonPath("$.long[0].market").value("TW")).andExpect(jsonPath("$.long[0].exchange").value("TWSE"))
                .andExpect(jsonPath("$.long[0].direction").value("LONG"))
                .andExpect(jsonPath("$.long[0].close").value(106))
                .andExpect(jsonPath("$.long[0].shortScore").value(0.8))
                .andExpect(jsonPath("$.long[0].midScore").value(1))
                .andExpect(jsonPath("$.long[0].technicalScore").value(1))
                .andExpect(jsonPath("$.long[0].chipScore").value(1))
                .andExpect(jsonPath("$.long[0].conditionValues.length()").value(0))
                .andExpect(jsonPath("$.short[0].code").value("T2")).andExpect(jsonPath("$.short[0].exchange").value("TPEX"))
                .andExpect(jsonPath("$.notes").isArray()).andExpect(jsonPath("$.disclaimer").isString());
        // 有條件：數值依條件順序；T2 沒有 RSI 資料，條件不成立
        postPicks("{\"strategy\":" + strategy("BOTH", rsi) + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.long[0].conditionValues[0].indicatorKey").value("RSI14"))
                .andExpect(jsonPath("$.long[0].conditionValues[0].value").value(65.5))
                .andExpect(jsonPath("$.short.length()").value(0));
        // 只做偏多時偏空是空陣列
        postPicks("{\"strategy\":" + strategy("LONG", TrialInputTest.NO_CONDITIONS) + "}")
                .andExpect(jsonPath("$.short.length()").value(0)).andExpect(jsonPath("$.long.length()").value(1));
    }

    @Test
    void picksRejectBadInputWithTheField() throws Exception {
        postPicks("{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.field").value("strategy"));
        postPicks("{\"principal\":1000,\"strategy\":" + strategy("LONG", TrialInputTest.NO_CONDITIONS) + "}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").value("principal"));
        postPicks("{\"strategy\":" + strategy("LONG", TrialInputTest.NO_CONDITIONS).replace("\"maxHoldingDays\":1",
                "\"maxHoldingDays\":61") + "}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.field").value("strategy.exit.maxHoldingDays"));
    }

    @Test
    void picksWithoutSnapshotsAre503() throws Exception {
        jdbc.update("DELETE FROM strategy_snapshot");
        postPicks("{\"strategy\":" + strategy("LONG", TrialInputTest.NO_CONDITIONS) + "}")
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("DATA_NOT_READY"));
    }

    // ---------------------------------------------------------------- templates ----

    @Test
    void noTemplatesStillHaveTheBenchmark() throws Exception {
        mvc.perform(get("/api/my-strategy/templates")).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataDate").isEmpty()).andExpect(jsonPath("$.templates.length()").value(0))
                .andExpect(jsonPath("$.principals[0]").value(30000)).andExpect(jsonPath("$.principals[3]").value(1000000))
                .andExpect(jsonPath("$.benchmark").isEmpty()).andExpect(jsonPath("$.disclaimer").isString());
        assertThat(templates.compute(false)).isTrue();
        assertThat(templates.compute(false)).as("資料日沒變就不重算").isFalse();
        mvc.perform(get("/api/my-strategy/templates")).andExpect(jsonPath("$.dataDate").value("2026-12-17"))
                .andExpect(jsonPath("$.templates.length()").value(0))
                .andExpect(jsonPath("$.benchmark.name").isString())
                .andExpect(jsonPath("$.benchmark.returnPct").value(3.0))
                .andExpect(jsonPath("$.benchmark.daily.length()").value(4))
                .andExpect(jsonPath("$.benchmark.daily[0].date").value("2026-12-14"))
                .andExpect(jsonPath("$.benchmark.daily[0].returnPct").value(0.0))
                .andExpect(jsonPath("$.benchmark.daily[1].returnPct").value(1.0));
    }

    @Test
    void importNeedsTheAdminToken() throws Exception {
        String body = "{\"templates\":[" + template("momentum", "LONG") + "]}";
        postTemplates(body, null).andExpect(status().isUnauthorized());
        postTemplates(body, "trigger-token-for-overview-test-000000").andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM my_strategy_template", Integer.class)).isZero();
    }

    @Test
    void importsAndPrecomputesEveryPrincipal() throws Exception {
        postTemplates("{\"templates\":[" + template("momentum", "LONG") + "," + template("trend-mid", "LONG")
                .replace("\"SHORT\"", "\"MID\"") + "]}", ADMIN).andExpect(status().isOk())
                .andExpect(jsonPath("$.templates.length()").value(2))
                .andExpect(jsonPath("$.templates[0].id").value("momentum"))
                .andExpect(jsonPath("$.templates[1].horizon").value("MID"));
        templates.awaitIdle();
        mvc.perform(get("/api/my-strategy/templates")).andExpect(status().isOk())
                .andExpect(jsonPath("$.dataDate").value("2026-12-17"))
                .andExpect(jsonPath("$.templates[0].name").value("短線動能"))
                .andExpect(jsonPath("$.templates[0].tagline").value("跟著短期強勢股"))
                .andExpect(jsonPath("$.templates[0].strategy.direction").value("LONG"))
                .andExpect(jsonPath("$.templates[0].strategy.exit.maxHoldingDays").value(1))
                .andExpect(jsonPath("$.templates[0].validation.from").value("2024-01-02"))
                .andExpect(jsonPath("$.templates[0].validation.summary").isString())
                .andExpect(jsonPath("$.templates[0].results.length()").value(4))
                .andExpect(jsonPath("$.templates[0].results[0].principal").value(30000))
                .andExpect(jsonPath("$.templates[0].results[3].principal").value(1000000))
                .andExpect(jsonPath("$.templates[0].results[0].result.from").value("2026-12-14"))
                .andExpect(jsonPath("$.templates[0].results[0].result.finalValue").isNumber())
                .andExpect(jsonPath("$.templates[0].results[0].result.daily.length()").value(4))
                .andExpect(jsonPath("$.templates[0].results[0].result.conclusion").isString())
                .andExpect(jsonPath("$.templates[1].results.length()").value(4))
                .andExpect(jsonPath("$.benchmark.returnPct").value(3.0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM my_strategy_template_result", Integer.class)).isEqualTo(8);

        // 整份取代成 0 份：結果一起清掉，大盤仍在
        postTemplates("{\"templates\":[]}", ADMIN).andExpect(status().isOk())
                .andExpect(jsonPath("$.templates.length()").value(0));
        templates.awaitIdle();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM my_strategy_template_result", Integer.class)).isZero();
        mvc.perform(get("/api/my-strategy/templates")).andExpect(jsonPath("$.benchmark.returnPct").value(3.0));
    }

    @Test
    void oneBadTemplateRejectsTheWholeImport() throws Exception {
        postTemplates("{\"templates\":[" + template("keep", "LONG") + "]}", ADMIN).andExpect(status().isOk());
        postTemplates("{\"templates\":[" + template("ok", "LONG") + "," + template("bad", "SHORT") + "]}", ADMIN)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.field").value("templates[1].strategy.direction"));
        StringBuilder six = new StringBuilder("{\"templates\":[");
        for (int i = 0; i < 6; i++) {
            six.append(i == 0 ? "" : ",").append(template("t" + i, "LONG"));
        }
        postTemplates(six.append("]}").toString(), ADMIN).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.field").value("templates"));
        templates.awaitIdle();
        mvc.perform(get("/api/my-strategy/templates")).andExpect(jsonPath("$.templates.length()").value(1))
                .andExpect(jsonPath("$.templates[0].id").value("keep"));
    }

    @Test
    void waitsForUserTrialsFirst() {
        org.mockito.Mockito.doReturn(true).when(trials).busy();
        templates.waitForTrialsNanos = 50_000_000L;
        try {
            assertThat(templates.compute(true)).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM my_strategy_template_state", Integer.class)).isZero();
            org.mockito.Mockito.doReturn(false).when(trials).busy();
            assertThat(templates.compute(true)).isTrue();
        } finally {
            org.mockito.Mockito.reset(trials);
            templates.waitForTrialsNanos = TemplateService.WAIT_FOR_TRIALS_MINUTES * 60_000_000_000L;
        }
    }

    @Test
    void doesNotComputeWhileTheScreenerRuns() {
        jdbc.update("UPDATE screener_lock SET owner = 'screener', heartbeat_at = CURRENT_TIMESTAMP WHERE id = 1");
        assertThat(templates.compute(true)).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM my_strategy_template_state", Integer.class)).isZero();
    }
}
