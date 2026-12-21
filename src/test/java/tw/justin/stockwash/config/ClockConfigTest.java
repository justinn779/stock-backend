package tw.justin.stockwash.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ClockConfigTest {

    private static final String NOW = "2026-12-14T10:00";
    private static final Instant START = Instant.parse("2026-12-14T02:00:00Z");

    @Test
    void fixedTimeStandsStillUnlessTicking() throws Exception {
        Clock fixed = new ClockConfig().clock(NOW, false);
        Clock ticking = new ClockConfig().clock(NOW, true);
        Thread.sleep(50);
        assertThat(fixed.instant()).isEqualTo(START);
        assertThat(ticking.instant()).isBetween(START.plusMillis(40), START.plusSeconds(30));
        assertThat(ticking.getZone()).isEqualTo(ClockConfig.TAIPEI);
    }

    /** 正式環境沒有設定 fixed-now，就算誤開 ticks 也是真實時間。 */
    @Test
    void ticksAloneDoesNotChangeRealTime() {
        assertThat(Duration.between(Instant.now(), new ClockConfig().clock("", true).instant()).abs())
                .isLessThan(Duration.ofSeconds(5));
    }
}
