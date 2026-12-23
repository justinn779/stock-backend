package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.job.JobLockStore;
import tw.justin.stockwash.market.MarketDataStore;

class StrategyDataServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);

    private final CorporateEventSync events = mock(CorporateEventSync.class);
    private final TotalReturnIndexSync index = mock(TotalReturnIndexSync.class);
    private final SnapshotBuilder snapshots = mock(SnapshotBuilder.class);
    private final SnapshotRunStore runs = mock(SnapshotRunStore.class);
    private final MarketDataStore marketData = mock(MarketDataStore.class);
    private final JobLockStore locks = mock(JobLockStore.class);

    private static Clock at(String taipei) {
        return Clock.fixed(LocalDateTime.parse(taipei).atZone(ClockConfig.TAIPEI).toInstant(), ClockConfig.TAIPEI);
    }

    private StrategyDataService service(String now, boolean enabled) {
        when(locks.tryLock(eq(JobLockStore.SNAPSHOT), any(), any())).thenReturn(true);
        when(runs.create(any(), any(), any(), any(), any())).thenAnswer(inv -> new SnapshotRunStore.Run(7,
                inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), Instant.EPOCH, null));
        when(snapshots.missingDays(any())).thenReturn(List.of(DAY));
        when(snapshots.buildMissing(any(), anyInt(), any())).thenReturn(new SnapshotBuilder.Result(1, 0));
        return new StrategyDataService(events, index, snapshots, runs, marketData, locks, at(now), enabled);
    }

    @Test
    void afterScreenerRunsEverythingUnderItsOwnLockOnceScreenerReleases() {
        StrategyDataService service = service("2026-12-19T06:40", true); // 週六早上的補跑：可以大量補算
        when(locks.isHeld(eq(JobLockStore.SCREENER), any())).thenReturn(true, false);
        service.afterScreenerPublished(DAY);
        verify(runs, timeout(5000)).finish(eq(7L), eq(SnapshotRunStore.Status.COMPLETED), any(), any());
        verify(events).syncThrough(eq(DAY), any());
        verify(index).syncThrough(eq(DAY), any());
        verify(snapshots).buildMissing(eq(DAY), eq(Integer.MAX_VALUE), any());
        verify(locks, timeout(5000)).unlock(eq(JobLockStore.SNAPSHOT), any());
        service.shutdown();
    }

    @Test
    void lateWeekdayEveningOnlyBuildsTheNewestDay() {
        StrategyDataService service = service("2026-12-18T21:30", true);
        service.afterScreenerPublished(DAY);
        verify(snapshots, timeout(5000)).buildMissing(eq(DAY), eq(1), any());
        service.shutdown();
    }

    @Test
    void sourceFailureStillBuildsSnapshotsAndIsRecorded() {
        StrategyDataService service = service("2026-12-19T10:00", true);
        when(events.syncThrough(any(), any())).thenThrow(new IllegalStateException("來源失敗"));
        assertThat(service.start(DAY, true).active()).isTrue();
        verify(runs, timeout(5000)).finish(eq(7L), eq(SnapshotRunStore.Status.FAILED),
                org.mockito.ArgumentMatchers.contains("公司事件：來源失敗"), any());
        verify(snapshots).buildMissing(eq(DAY), anyInt(), any());
        service.shutdown();
    }

    @Test
    void nothingToDoReturnsACompletedRecordWithoutStarting() {
        StrategyDataService service = service("2026-12-19T10:00", true);
        when(snapshots.missingDays(any())).thenReturn(List.of());
        when(events.isCurrent(DAY)).thenReturn(true);
        when(index.isCurrent(DAY)).thenReturn(true);
        StrategyDataService.Trigger trigger = service.start(DAY, true);
        assertThat(trigger.active()).isFalse();
        assertThat(trigger.run().status()).isEqualTo(SnapshotRunStore.Status.COMPLETED);
        verify(locks, never()).announce(anyInt(), any(), anyLong());
        service.shutdown();
    }

    @Test
    void disabledDoesNothing() throws InterruptedException {
        StrategyDataService service = service("2026-12-19T10:00", false);
        service.afterScreenerPublished(DAY);
        Thread.sleep(200);
        verify(locks, never()).tryLock(anyInt(), any(), any());
        service.shutdown();
    }
}
