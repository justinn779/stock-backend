package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.job.JobLockStore;

/** 排隊上限、讓給每日選股（back.md BE7）。資料載入換成會卡住的假物件。 */
class TrialServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);

    private final TrialData data = mock(TrialData.class);
    private final JobLockStore locks = mock(JobLockStore.class);
    private final CountDownLatch started = new CountDownLatch(1);
    private final TrialService service;

    TrialServiceTest() {
        when(data.readyDate()).thenReturn(Optional.of(DAY));
        when(locks.isHeld(anyInt(), any(Duration.class))).thenReturn(false);
        when(data.load(any(), any())).thenAnswer(inv -> {
            BooleanSupplier cancelled = inv.getArgument(1);
            started.countDown();
            while (!cancelled.getAsBoolean()) {
                Thread.sleep(5);
            }
            throw new CancellationException();
        });
        service = new TrialService(data, locks, new MyStrategyProperties(3, new BigDecimal("0.585"), 100, 100, 100),
                mock(org.springframework.jdbc.core.JdbcTemplate.class));
    }

    private static String body(long principal) {
        return TrialInputTest.body(String.valueOf(principal), TrialInputTest.SCORE, "LONG",
                TrialInputTest.NO_CONDITIONS, TrialInputTest.EXIT, TrialInputTest.EQUAL, TrialInputTest.TAIL);
    }

    private TrialService.Status awaitStatus(String id, TrialService.Status expected) throws InterruptedException {
        for (int i = 0; i < 400 && service.find(id).status() != expected; i++) {
            Thread.sleep(5);
        }
        return service.find(id).status();
    }

    @Test
    void queueHoldsFiveAndYieldInterruptsEverything() throws Exception {
        TrialService.Trial running = service.submit(body(1_000_000), "ip").trial();
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
        TrialService.Trial last = null;
        for (int i = 1; i <= TrialService.MAX_QUEUE; i++) {
            last = service.submit(body(1_000_000 + i), "ip").trial();
        }
        assertThat(last.status()).isEqualTo(TrialService.Status.QUEUED);
        assertThat(last.queueAhead()).isEqualTo(TrialService.MAX_QUEUE);
        // 相同的編號不佔排隊
        assertThat(service.submit(body(1_000_000), "ip").trial().id()).isEqualTo(running.id());
        assertThatThrownBy(() -> service.submit(body(2_000_000), "ip")).isInstanceOfSatisfying(
                RetryLaterException.class, e -> {
                    assertThat(e.code()).isEqualTo("TRIAL_BUSY");
                    assertThat(e.retryAfterSeconds()).isPositive();
                });

        service.yieldToScreener();
        assertThat(service.find(last.id()).status()).isEqualTo(TrialService.Status.INTERRUPTED);
        assertThat(awaitStatus(running.id(), TrialService.Status.INTERRUPTED))
                .isEqualTo(TrialService.Status.INTERRUPTED);
        assertThat(service.find(running.id()).message()).contains("每日選股");
        verify(data).release();
        // 中斷的可以重新送出
        assertThat(service.submit(body(1_000_001), "ip").trial().status()).isIn(TrialService.Status.QUEUED,
                TrialService.Status.RUNNING);
    }

    @Test
    void rejectsWhileScreenerHoldsTheLock() {
        when(locks.isHeld(JobLockStore.TUNING, Duration.ofMinutes(30))).thenReturn(true);
        assertThatThrownBy(() -> service.submit(body(1_000_000), "ip"))
                .hasFieldOrPropertyWithValue("code", "SCREENER_PRIORITY");
    }
}
