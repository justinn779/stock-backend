package tw.justin.stockwash.screener;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 驗收條件 A6 的成功率與 A11 的對照組加權。 */
class PerformanceCalculatorTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 14);

    private static ScreenerStore.OutcomeRow row(Direction direction, String status, String change) {
        return new ScreenerStore.OutcomeRow(DAY, direction, status, DAY.plusDays(1),
                change == null ? null : new BigDecimal(change));
    }

    private static ScreenerStore.Control control(Direction direction, int sample, int hit, int selected,
            int selectedHit) {
        return new ScreenerStore.Control(DAY, direction, "v1", DAY.plusDays(1), sample, hit, selected, selectedHit);
    }

    private static PerformanceCalculator.Group group(ScreenerStore.Control control, ScreenerStore.OutcomeRow... rows) {
        return new PerformanceCalculator.Group(Arrays.asList(rows), control);
    }

    @Test
    void countsRatesAndDirectionalChange() {
        ScreenerDtos.Stats s = PerformanceCalculator.summary(List.of(
                group(null, row(Direction.LONG, "SUCCESS", "3"), row(Direction.LONG, "FAILED", "-2"),
                        row(Direction.LONG, "UNDETERMINED", "9"), row(Direction.LONG, "PENDING", null)),
                group(null, row(Direction.SHORT, "MISSED", "-1"))));
        assertThat(List.of(s.success(), s.failed(), s.missed(), s.undetermined(), s.pending()))
                .containsExactly(1, 1, 1, 1, 1);
        assertThat(s.successRate()).isEqualByComparingTo("33.3333");
        // (3 − 2 + 1) ÷ 3：偏空時下跌為正，無法判定的不計
        assertThat(s.avgDirectionalChangePct()).isEqualByComparingTo("0.6667");
        assertThat(s.controlHitRate()).isNull();
        assertThat(s.dailyHitRate()).isNull();
    }

    /** 第一天選 3 檔但只有 1 檔在結果日有成交，權重是 1 不是 3。第三天沒有選出，不計入。 */
    @Test
    void controlIsWeightedByTradedSelections() {
        ScreenerDtos.Stats s = PerformanceCalculator.summary(List.of(
                group(control(Direction.LONG, 100, 80, 1, 1), row(Direction.LONG, "SUCCESS", "1"),
                        row(Direction.LONG, "UNDETERMINED", null), row(Direction.LONG, "UNDETERMINED", null)),
                group(control(Direction.LONG, 200, 40, 3, 0), row(Direction.LONG, "FAILED", "1"),
                        row(Direction.LONG, "FAILED", "1"), row(Direction.LONG, "PENDING", null)),
                group(control(Direction.LONG, 300, 300, 0, 0))));
        // (80% × 1 + 20% × 3) ÷ 4
        assertThat(s.controlHitRate()).isEqualByComparingTo("35");
        assertThat(s.controlSample()).isEqualTo(300);
        assertThat(s.dailyHitRate()).as("等待分鐘資料的也計入").isEqualByComparingTo("25");
        assertThat(s.dailyHitSample()).isEqualTo(4);
    }

    @Test
    void dailyUsesPlainControlRate() {
        ScreenerDtos.Stats s = PerformanceCalculator.daily(group(control(Direction.SHORT, 3, 1, 0, 0)));
        assertThat(s.controlHitRate()).isEqualByComparingTo("33.3333");
        assertThat(s.successRate()).isNull();
    }
}
