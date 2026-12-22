package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.job.JobLockStore;

class StrategyDataServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);

    private final CorporateEventSync events = mock(CorporateEventSync.class);
    private final TotalReturnIndexSync index = mock(TotalReturnIndexSync.class);
    private final JobLockStore locks = mock(JobLockStore.class);

    @Test
    void runsBothSyncsUnderItsOwnLockAfterScreenerReleases() {
        when(locks.tryLock(eq(JobLockStore.SNAPSHOT), any(), any())).thenReturn(true);
        when(locks.isHeld(eq(JobLockStore.SCREENER), any())).thenReturn(true, false);
        StrategyDataService service = new StrategyDataService(events, index, locks, true);
        service.afterScreenerPublished(DAY);
        verify(index, timeout(5000)).syncThrough(eq(DAY), any());
        verify(events).syncThrough(eq(DAY), any());
        verify(locks, timeout(5000)).unlock(eq(JobLockStore.SNAPSHOT), any());
        service.shutdown();
    }

    @Test
    void sourceFailureIsOnlyLogged() {
        when(locks.tryLock(eq(JobLockStore.SNAPSHOT), any(), any())).thenReturn(true);
        when(events.syncThrough(any(), any())).thenThrow(new IllegalStateException("來源失敗"));
        StrategyDataService service = new StrategyDataService(events, index, locks, true);
        assertThat(service.start(DAY)).isTrue();
        verify(locks, timeout(5000)).unlock(eq(JobLockStore.SNAPSHOT), any());
        verify(index, never()).syncThrough(any(), any());
        service.shutdown();
    }

    @Test
    void disabledDoesNothing() throws InterruptedException {
        StrategyDataService service = new StrategyDataService(events, index, locks, false);
        service.afterScreenerPublished(DAY);
        Thread.sleep(200);
        verify(locks, never()).tryLock(anyInt(), any(), any());
        service.shutdown();
    }

    private static int anyInt() {
        return org.mockito.ArgumentMatchers.anyInt();
    }
}
