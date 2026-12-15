package tw.justin.stockwash.market;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tw.justin.stockwash.config.ClockConfig;

class TwDatesTest {

    private static Clock at(String taipei) {
        return Clock.fixed(LocalDateTime.parse(taipei).atZone(ClockConfig.TAIPEI).toInstant(), ClockConfig.TAIPEI);
    }

    @ParameterizedTest
    @CsvSource({ "2026-12-14T13:59,2026-12-11", // 週一 14:00 以前是上週五
            "2026-12-14T14:00,2026-12-14", "2026-12-14T22:07,2026-12-14", "2026-12-15T06:37,2026-12-14",
            "2026-12-19T06:37,2026-12-18", "2026-12-20T22:07,2026-12-18" })
    void dataDate(String now, LocalDate expected) {
        assertThat(TwDates.dataDate(at(now))).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({ "2026-12-14,2026-12-15T08:59,false", "2026-12-14,2026-12-15T09:00,true",
            "2026-12-18,2026-12-20T12:00,false", "2026-12-18,2026-12-21T08:59,false",
            "2026-12-18,2026-12-21T09:00,true" })
    void expiresWhenNextWeekdayOpens(LocalDate dataDate, String now, boolean expected) {
        assertThat(TwDates.isExpired(dataDate, at(now))).isEqualTo(expected);
    }
}
