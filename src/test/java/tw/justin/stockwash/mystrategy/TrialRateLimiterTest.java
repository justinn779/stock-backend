package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TrialRateLimiterTest {

    private static final long SECOND = 1_000_000_000L;

    @Test
    void perMinutePerHourAndGlobal() {
        AtomicLong now = new AtomicLong(0);
        TrialRateLimiter limiter = new TrialRateLimiter(2, 3, 4, now::get);
        limiter.acquire("a");
        limiter.acquire("a");
        assertThatThrownBy(() -> limiter.acquire("a")).isInstanceOfSatisfying(RetryLaterException.class,
                e -> assertThat(e.retryAfterSeconds()).isEqualTo(60));
        now.set(61 * SECOND);
        limiter.acquire("a");
        now.set(130 * SECOND);
        assertThatThrownBy(() -> limiter.acquire("a")).isInstanceOfSatisfying(RetryLaterException.class,
                e -> assertThat(e.retryAfterSeconds()).isEqualTo(3600 - 130));
        limiter.acquire("b");
        assertThatThrownBy(() -> limiter.acquire("c")).hasMessageContaining("使用的人太多");
        now.set(3600 * SECOND);
        limiter.acquire("c");
    }
}
