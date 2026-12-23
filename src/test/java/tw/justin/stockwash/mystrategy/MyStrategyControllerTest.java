package tw.justin.stockwash.mystrategy;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tw.justin.stockwash.market.EventReportClient;

/** 快照觸發端點的格式、憑證與 409。外部來源換成假的，沒有任何事件與指數。 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:mystrategyapi;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false", "stockwash.screener.trigger-token=test-trigger" })
@AutoConfigureMockMvc
class MyStrategyControllerTest {

    private static final String TOKEN = "Bearer test-trigger";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @MockitoBean
    EventReportClient client;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM market_data_day");
        jdbc.update("UPDATE screener_lock SET owner = NULL, heartbeat_at = NULL");
        for (String source : new String[] { "TWSE_PRICE", "TPEX_PRICE" }) {
            jdbc.update("INSERT INTO market_data_day (source, trade_date, status, row_count, fetched_at) "
                    + "VALUES (?, ?, 'COMPLETE', 1, CURRENT_TIMESTAMP)", source, LocalDate.of(2026, 12, 18));
        }
    }

    @Test
    void requiresTheTriggerToken() throws Exception {
        mvc.perform(post("/api/my-strategy/snapshot-runs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/my-strategy/snapshot-runs/1")).andExpect(status().isUnauthorized());
    }

    @Test
    void startsARunAndReportsIt() throws Exception {
        String body = mvc.perform(post("/api/my-strategy/snapshot-runs").header("Authorization", TOKEN))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.dataDate").value("2026-12-18")).andExpect(jsonPath("$.step").isString())
                .andExpect(jsonPath("$.startedAt").isString()).andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(body.replaceAll(".*\"id\":(\\d+).*", "$1"));
        mvc.perform(get("/api/my-strategy/snapshot-runs/" + id).header("Authorization", TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        mvc.perform(get("/api/my-strategy/snapshot-runs/999999").header("Authorization", TOKEN))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RUN_NOT_FOUND"));
    }

    @Test
    void screenerRunningIs409() throws Exception {
        jdbc.update("UPDATE screener_lock SET owner = 'x', heartbeat_at = CURRENT_TIMESTAMP WHERE id = 1");
        mvc.perform(post("/api/my-strategy/snapshot-runs").header("Authorization", TOKEN))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SCREENER_PRIORITY"));
    }
}
