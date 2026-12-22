package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RocDatesTest {

    @ParameterizedTest
    @CsvSource({ "114年03月18日,2025-03-18", "114/06/23,2025-06-23", "1140811,2025-08-11", "115年12月01日,2026-12-01",
            "' 114/06/23 ',2025-06-23", "2025-06-18,2025-06-18", "20250618,2025-06-18" })
    void parsesEveryFormat(String text, LocalDate expected) {
        assertThat(RocDates.parse(text)).isEqualTo(expected);
    }

    @Test
    void rejectsUnknown() {
        assertThatThrownBy(() -> RocDates.parse("--")).isInstanceOf(IllegalArgumentException.class);
    }
}
