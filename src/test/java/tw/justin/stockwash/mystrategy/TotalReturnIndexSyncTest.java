package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tw.justin.stockwash.market.EventReportClient;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:indextr;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
class TotalReturnIndexSyncTest {

    private static final List<String> FIELDS = List.of("日　期", "發行量加權股價報酬指數");

    @MockitoBean
    EventReportClient client;
    @Autowired
    TotalReturnIndexSync sync;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM index_price_history");
        jdbc.update("INSERT INTO index_price_history (index_code, trade_date, close_price, fetched_at) "
                + "VALUES ('TAIEX', DATE '2026-12-01', 27000, CURRENT_TIMESTAMP)");
        when(client.totalReturnIndex(any())).thenReturn(List.of());
    }

    @Test
    void storesUnderItsOwnCodeAndUpdatesCorrections() {
        when(client.totalReturnIndex(LocalDate.of(2026, 12, 1))).thenReturn(List.of(new EventReportClient.Table(FIELDS,
                List.of(List.of("115/12/01", "96,064.46"), List.of("115/12/02", "95,398.35"), List.of("115/12/21", "97,000.00")))));
        sync.syncThrough(LocalDate.of(2026, 12, 18), () -> false);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM index_price_history WHERE index_code = 'TAIEX_TR'",
                Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT close_price FROM index_price_history WHERE index_code = 'TAIEX'",
                java.math.BigDecimal.class)).isEqualByComparingTo("27000");

        when(client.totalReturnIndex(LocalDate.of(2026, 12, 1))).thenReturn(List.of(new EventReportClient.Table(FIELDS,
                List.of(List.of("115/12/01", "96,000.00"), List.of("115/12/02", "95,398.35")))));
        sync.syncThrough(LocalDate.of(2026, 12, 18), () -> false);
        assertThat(jdbc.queryForObject("SELECT close_price FROM index_price_history WHERE index_code = 'TAIEX_TR' "
                + "AND trade_date = DATE '2026-12-01'", java.math.BigDecimal.class)).isEqualByComparingTo("96000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM index_price_history WHERE index_code = 'TAIEX_TR'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void firstRunBackfillsMonthly() {
        sync.syncThrough(LocalDate.of(2026, 12, 18), () -> false);
        org.mockito.Mockito.verify(client, org.mockito.Mockito.times(14)).totalReturnIndex(any());
    }
}
