package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:snapshots;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
class SnapshotStoreTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);

    @Autowired
    SnapshotStore store;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM strategy_snapshot");
    }

    @Test
    void savesReplacesAndLoadsARange() {
        store.save(DailySnapshotTest.sample(DAY.minusDays(1)));
        store.save(DailySnapshotTest.sample(DAY));
        store.save(DailySnapshotTest.sample(DAY));
        assertThat(store.currentDates(DAY.minusDays(5), DAY)).containsExactly(DAY.minusDays(1), DAY);
        assertThat(store.load(DAY.minusDays(5), DAY)).extracting(DailySnapshot::date)
                .containsExactly(DAY.minusDays(1), DAY);
    }

    @Test
    void skipsOldFormatVersions() {
        store.save(DailySnapshotTest.sample(DAY));
        jdbc.update("UPDATE strategy_snapshot SET format_version = 0");
        assertThat(store.currentDates(DAY, DAY)).isEmpty();
        assertThat(store.load(DAY, DAY)).isEmpty();
    }

    @Test
    void prunesToRetention() {
        for (int i = 0; i < SnapshotStore.RETENTION_DAYS + 3; i++) {
            store.save(DailySnapshotTest.sample(DAY.minusDays(i)));
        }
        assertThat(store.prune()).isEqualTo(3);
        assertThat(store.currentDates(DAY.minusYears(2), DAY)).hasSize(SnapshotStore.RETENTION_DAYS)
                .first().isEqualTo(DAY.minusDays(SnapshotStore.RETENTION_DAYS - 1));
    }
}
