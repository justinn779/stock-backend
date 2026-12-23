package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tw.justin.stockwash.market.EventReportClient;
import tw.justin.stockwash.market.Exchange;

/**
 * 在真的 PostgreSQL 上跑 V1～V20 並使用 007-1 的資料表。平常略過，只有設定 STOCKWASH_PG_TEST_URL 時執行
 * （例如 jdbc:postgresql://127.0.0.1:15432/stockwash_qa，帳密 stockwash/stockwash，要是空的資料庫）。
 */
@EnabledIfEnvironmentVariable(named = "STOCKWASH_PG_TEST_URL", matches = "jdbc:postgresql:.+")
@SpringBootTest(properties = { "stockwash.scheduler.enabled=false", "stockwash.my-strategy.data-sync-enabled=false",
        "stockwash.my-strategy.trial-days=3", "stockwash.my-strategy.cache-dir=${java.io.tmpdir}/stockwash-pg-test" })
class PostgresV20Test {

    private static final LocalDate D0 = LocalDate.of(2026, 12, 14);

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> System.getenv("STOCKWASH_PG_TEST_URL"));
        r.add("spring.datasource.username", () -> "stockwash");
        r.add("spring.datasource.password", () -> "stockwash");
        r.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    SnapshotStore snapshots;
    @Autowired
    CorporateEventStore events;
    @Autowired
    SnapshotRunStore runs;
    @MockitoBean
    EventReportClient client;

    @Test
    void v20WorksOnPostgres() {
        assertThat(jdbc.queryForObject("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1",
                String.class)).isEqualTo("20");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM screener_lock WHERE id = 3", Integer.class)).isOne();

        events.replace(Exchange.TWSE, EventType.DIVIDEND, D0, D0.plusDays(5), List.of(new CorporateEvent("2330",
                D0.plusDays(1), EventType.DIVIDEND, new BigDecimal("1050.00"), new BigDecimal("1045.00"))));
        events.replace(Exchange.TWSE, EventType.DIVIDEND, D0, D0.plusDays(5), List.of(new CorporateEvent("2330",
                D0.plusDays(1), EventType.DIVIDEND, new BigDecimal("1050.00"), new BigDecimal("1044.00"))));
        assertThat(events.between(D0, D0.plusDays(5))).singleElement()
                .satisfies(e -> assertThat(e.referencePrice()).isEqualByComparingTo("1044"));
        events.markFetched("TWSE_DIVIDEND", D0);
        events.markFetched("TWSE_DIVIDEND", D0.plusDays(5));
        assertThat(events.fetchedThrough("TWSE_DIVIDEND")).contains(D0.plusDays(5));

        SnapshotRunStore.Run run = runs.create(D0, SnapshotRunStore.Status.RUNNING, "開始", null, Instant.now());
        runs.finish(run.id(), SnapshotRunStore.Status.COMPLETED, "完成", Instant.now());
        assertThat(runs.find(run.id())).get().extracting(SnapshotRunStore.Run::status)
                .isEqualTo(SnapshotRunStore.Status.COMPLETED);

        for (int i = 0; i < 4; i++) {
            BigDecimal c = BigDecimal.valueOf(100 + i);
            snapshots.save(new DailySnapshot(D0.plusDays(i),
                    List.of(new DailySnapshot.Stock("2330", true, 1, 1, 1, 1, BigDecimal.ONE, BigDecimal.ZERO,
                            new BigDecimal("2.000000000000"), DailySnapshot.noValues())),
                    List.of(new DailySnapshot.Bar("2330", c, c, c, c))));
        }
        snapshots.save(snapshots.load(D0, D0).get(0)); // 同一天取代
        List<byte[]> payloads = snapshots.loadPayloads(D0, D0.plusDays(3));
        assertThat(payloads).hasSize(4);
        assertThat(snapshots.lastTransferFormat()).isEqualTo("binary");
        long stored = jdbc.queryForObject("SELECT SUM(octet_length(payload)) FROM strategy_snapshot", Long.class);
        assertThat(payloads.stream().mapToLong(b -> b.length).sum()).isEqualTo(stored);
        assertThat(DailySnapshot.decode(payloads.get(3)).bars().get(0).close()).isEqualByComparingTo("103");
        assertThat(snapshots.latestDates(D0.plusDays(3), 10)).hasSize(4);
    }
}
