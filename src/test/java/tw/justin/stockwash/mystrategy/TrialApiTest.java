package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

/** 試算 API（back.md BE7、L8）：格式、400 欄位、409、503、429、相同參數只算一次。試算天數縮小成 3 天。 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:trialapi;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false", "stockwash.my-strategy.data-sync-enabled=false",
        "stockwash.my-strategy.trial-days=3", "stockwash.my-strategy.limit-per-minute=3",
        "stockwash.my-strategy.cache-dir=${java.io.tmpdir}/stockwash-trial-api-test" })
@AutoConfigureMockMvc
class TrialApiTest {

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
    @MockitoBean
    EventReportClient client;

    @BeforeEach
    void seed() {
        data.release();
        jdbc.update("UPDATE screener_lock SET owner = NULL, heartbeat_at = NULL");
        jdbc.update("DELETE FROM strategy_snapshot");
        jdbc.update("DELETE FROM index_price_history WHERE index_code = 'TAIEX_TR'");
        jdbc.update("DELETE FROM corporate_event_progress");
        jdbc.update("DELETE FROM stock_listing WHERE code = 'T1'");
        jdbc.update("INSERT INTO stock_listing (code, name, exchange, seen_date) VALUES ('T1', '測試股', 'TWSE', ?)", D0);
        String[] closes = { "100", "102", "104", "106" };
        for (int i = 0; i < closes.length; i++) {
            LocalDate d = D0.plusDays(i);
            BigDecimal c = new BigDecimal(closes[i]);
            snapshots.save(new DailySnapshot(d,
                    List.of(new DailySnapshot.Stock("T1", true, 1, 1, 1, 1, BigDecimal.ONE, BigDecimal.ZERO,
                            new BigDecimal("2.000000000000"), DailySnapshot.noValues())),
                    List.of(new DailySnapshot.Bar("T1", c, c, c, c))));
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

    private static String body(long principal) {
        return TrialInputTest.body(String.valueOf(principal), TrialInputTest.SCORE, "LONG",
                TrialInputTest.NO_CONDITIONS, TrialInputTest.EXIT, TrialInputTest.EQUAL, TrialInputTest.TAIL);
    }

    private ResultActions submit(String body, String ip) throws Exception {
        return mvc.perform(post("/api/my-strategy/trials").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Forwarded-For", "203.0.113.9, " + ip));
    }

    private String awaitDone(String id) throws Exception {
        for (int i = 0; i < 200; i++) {
            String json = mvc.perform(get("/api/my-strategy/trials/" + id)).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            if (!json.contains("\"QUEUED\"") && !json.contains("\"RUNNING\"")) {
                return json;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("試算沒有結束");
    }

    private static String id(String json) {
        return json.replaceAll(".*\"id\":\"([0-9a-f]+)\".*", "$1");
    }

    @Test
    void runsATrialOnceAndReturnsTheSameResult() throws Exception {
        String first = submit(body(1_000_000), "10.0.0.1").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.dataDate").value("2026-12-17")).andExpect(jsonPath("$.principal").value(1000000))
                .andExpect(jsonPath("$.strategy.direction").value("LONG"))
                .andExpect(jsonPath("$.strategy.exit.maxHoldingDays").value(1)).andReturn().getResponse()
                .getContentAsString();
        String id = id(first);
        String done = awaitDone(id);
        assertThat(done).contains("\"status\":\"COMPLETED\"");
        mvc.perform(get("/api/my-strategy/trials/" + id)).andExpect(jsonPath("$.result.from").value("2026-12-14"))
                .andExpect(jsonPath("$.result.to").value("2026-12-17"))
                .andExpect(jsonPath("$.result.settings.trialDays").value(3))
                .andExpect(jsonPath("$.result.daily.length()").value(4))
                .andExpect(jsonPath("$.result.disclaimer").isString()).andExpect(jsonPath("$.queueAhead").isEmpty());
        // 已有結果：200、同一個編號，而且不計次（每分鐘上限是 3）
        for (int i = 0; i < 5; i++) {
            submit(body(1_000_000), "10.0.0.1").andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        }
        mvc.perform(get("/api/my-strategy/trials/" + id + "/trades")).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(50))
                .andExpect(jsonPath("$.items[0].code").value("T1")).andExpect(jsonPath("$.items[0].name").value("測試股"))
                .andExpect(jsonPath("$.items[0].status").isString());
        mvc.perform(get("/api/my-strategy/trials/" + id + "/trades?size=501")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.field").value("size"));
    }

    @Test
    void rateLimitsPerIpWithRetryAfter() throws Exception {
        for (int i = 0; i < 3; i++) {
            awaitDone(id(submit(body(2_000_000 + i), "10.0.0.2").andReturn().getResponse().getContentAsString()));
        }
        submit(body(2_000_100), "10.0.0.2").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED")).andExpect(header().exists("Retry-After"));
        // 只看 X-Forwarded-For 最右邊的值，別的來源不受影響
        submit(body(2_000_100), "10.0.0.3").andExpect(status().isAccepted());
    }

    @Test
    void invalidParametersNameTheField() throws Exception {
        submit(body(9_999), "10.0.0.4").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER")).andExpect(jsonPath("$.field").value("principal"));
        submit("{oops", "10.0.0.4").andExpect(status().isBadRequest()).andExpect(jsonPath("$.field").isEmpty());
    }

    @Test
    void notFoundAndPriority() throws Exception {
        mvc.perform(get("/api/my-strategy/trials/abc")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRIAL_NOT_FOUND"));
        mvc.perform(get("/api/my-strategy/trials/abc/trades")).andExpect(status().isNotFound());
        jdbc.update("UPDATE screener_lock SET owner = 'x', heartbeat_at = CURRENT_TIMESTAMP WHERE id = 1");
        submit(body(3_000_000), "10.0.0.5").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SCREENER_PRIORITY"));
    }

    @Test
    void dataNotReadyUntilEventsAreFetched() throws Exception {
        jdbc.update("DELETE FROM corporate_event_progress WHERE source LIKE 'TPEX%'");
        submit(body(4_000_000), "10.0.0.6").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DATA_NOT_READY"));
    }

    @Test
    void usesTheNewestDayEveryDatasetHas() throws Exception {
        // 指數只到第 3 天：試算用第 3 天，但第 3 天往前只有 3 天快照，不夠 3 + 1 天
        jdbc.update("DELETE FROM index_price_history WHERE index_code = 'TAIEX_TR' AND trade_date = ?", D0.plusDays(3));
        assertThat(data.readyDate()).isEmpty();
        jdbc.update("INSERT INTO index_price_history (index_code, trade_date, close_price, fetched_at) "
                + "VALUES ('TAIEX_TR', ?, 1030, CURRENT_TIMESTAMP)", D0.plusDays(3));
        assertThat(data.readyDate()).contains(D0.plusDays(3));
    }

    @Test
    void releasedDataReloadsFromTheTempFile() {
        TrialData.Window first = data.load(D0.plusDays(3), () -> false);
        assertThat(first.days().size()).isEqualTo(4);
        assertThat(data.load(D0.plusDays(3), () -> false)).isSameAs(first);
        data.release();
        jdbc.update("DELETE FROM strategy_snapshot");
        TrialData.Window again = data.load(D0.plusDays(3), () -> false);
        assertThat(again).isNotSameAs(first);
        assertThat(again.days().size()).isEqualTo(4);
        assertThat(again.benchmark()).hasSize(4);
    }

    @Test
    void optionsNeedNoTokenAndListEveryCondition() throws Exception {
        mvc.perform(get("/api/my-strategy/options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.defaults.principal").value(100000))
                .andExpect(jsonPath("$.defaults.strategy.direction").value("LONG"))
                .andExpect(jsonPath("$.defaults.strategy.allocation.amountPerStock").isEmpty())
                .andExpect(jsonPath("$.indicators.length()").value(ConditionKey.values().length))
                .andExpect(jsonPath("$.indicators[0].key").value("CHIP_INSTITUTIONAL_NET"))
                .andExpect(jsonPath("$.indicators[0].min").isEmpty())
                .andExpect(jsonPath("$.ranges[?(@.field == 'strategy.exit.takeProfit.PCT')].max").value(100))
                .andExpect(jsonPath("$.maxConditions").value(5)).andExpect(jsonPath("$.operators.length()").value(4));
    }
}
