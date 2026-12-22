package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdjustmentFactorsTest {

    private static final LocalDate D1 = LocalDate.of(2026, 6, 1);
    private static final LocalDate D2 = LocalDate.of(2026, 6, 2);
    private static final LocalDate D3 = LocalDate.of(2026, 6, 3);

    private static CorporateEvent event(String code, LocalDate date, EventType type, String before, String ref) {
        return new CorporateEvent(code, date, type, new BigDecimal(before), new BigDecimal(ref));
    }

    @Test
    void eventOnBuyDayIsNotAdjusted() {
        AdjustmentFactors f = new AdjustmentFactors(List.of(event("2330", D1, EventType.DIVIDEND, "100", "95")));
        assertThat(f.between("2330", D1, D1)).isEqualTo(1.0);
        assertThat(f.between("2330", D1, D3)).isEqualTo(1.0);
    }

    @Test
    void eventAfterBuyDayIsAdjusted() {
        AdjustmentFactors f = new AdjustmentFactors(List.of(event("2330", D2, EventType.DIVIDEND, "100", "95")));
        assertThat(f.between("2330", D1, D1)).isEqualTo(1.0);
        assertThat(f.between("2330", D1, D2)).isCloseTo(100.0 / 95, within(1e-12));
        assertThat(f.between("2330", D1, D3)).isCloseTo(100.0 / 95, within(1e-12));
        assertThat(f.between("2317", D1, D3)).isEqualTo(1.0);
    }

    @Test
    void twoEventsOnTheSameDayMultiply() {
        AdjustmentFactors f = new AdjustmentFactors(List.of(event("1101", D2, EventType.DIVIDEND, "100", "90"),
                event("1101", D2, EventType.CAPITAL_REDUCTION, "90", "120")));
        assertThat(f.on("1101", D2)).isCloseTo(100.0 / 90 * 90 / 120, within(1e-12));
        assertThat(f.between("1101", D1, D3)).isCloseTo(100.0 / 120, within(1e-12));
    }

    @Test
    void eventsOnSeveralDaysAccumulate() {
        AdjustmentFactors f = new AdjustmentFactors(List.of(event("2330", D2, EventType.DIVIDEND, "100", "95"),
                event("2330", D3, EventType.DIVIDEND, "50", "40")));
        assertThat(f.between("2330", D1, D3)).isCloseTo(100.0 / 95 * 50 / 40, within(1e-12));
        assertThat(f.between("2330", D2, D3)).isCloseTo(50.0 / 40, within(1e-12));
    }

    @Test
    void adjustedPrevCloseAvoidsFakeDropOnExDividendDay() {
        AdjustmentFactors f = new AdjustmentFactors(List.of(event("2330", D2, EventType.DIVIDEND, "100", "95")));
        assertThat(f.adjustedPrevClose("2330", D2, 100)).isCloseTo(95, within(1e-9));
        assertThat(f.adjustedPrevClose("2330", D3, 96)).isEqualTo(96);
    }
}
