package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdjustmentCheckTest {

    private static final LocalDate D0 = LocalDate.of(2026, 12, 14);

    private static DailySnapshot day(int offset, String... codeAndClose) {
        List<DailySnapshot.Bar> bars = new java.util.ArrayList<>();
        for (int i = 0; i < codeAndClose.length; i += 2) {
            BigDecimal c = new BigDecimal(codeAndClose[i + 1]);
            bars.add(new DailySnapshot.Bar(codeAndClose[i], c, c, c, c));
        }
        return new DailySnapshot(D0.plusDays(offset), List.of(), bars);
    }

    @Test
    void flagsOnlyUnexplainedJumps() {
        // A：除權息 100 → 50，有事件，不警告；B：沒有事件跌一半，警告；C：第二天才上市，不警告；D：漲 10%，不警告
        TrialDays days = TrialDays.of(List.of(day(0, "A", "100", "B", "100", "D", "100"),
                day(1, "A", "50", "B", "50", "C", "30", "D", "110"), day(2, "C", "31")));
        AdjustmentFactors factors = new AdjustmentFactors(List.of(new CorporateEvent("A", D0.plusDays(1),
                EventType.DIVIDEND, new BigDecimal("100"), new BigDecimal("50"))));
        assertThat(AdjustmentCheck.check(days, factors)).singleElement().satisfies(s -> {
            assertThat(s.code()).isEqualTo("B");
            assertThat(s.date()).isEqualTo(D0.plusDays(1));
            assertThat(s.movePct()).isEqualTo(-50.0);
        });
    }

    /** 7801 這類新上市股前 5 個交易日沒有漲跌幅限制：資料中途第一次成交後的 5 天內不警告，第 6 天起照常檢查。 */
    @Test
    void skipsTheFirstFiveDaysOfNewListings() {
        // A 從第一天就有：第 2 天跳 50% 仍警告。N 第 1 天才上市：第 1～5 天（索引 1～5）每天漲 30% 不警告，第 6 天再跳就警告
        TrialDays days = TrialDays.of(List.of(day(0, "A", "100"), day(1, "A", "150", "N", "10"),
                day(2, "A", "150", "N", "13"), day(3, "A", "150", "N", "16.9"), day(4, "A", "150", "N", "21.97"),
                day(5, "A", "150", "N", "28.56"), day(6, "A", "150", "N", "40")));
        assertThat(AdjustmentCheck.check(days, new AdjustmentFactors(List.of())))
                .extracting(AdjustmentCheck.Suspect::code, AdjustmentCheck.Suspect::date)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("A", D0.plusDays(1)),
                        org.assertj.core.groups.Tuple.tuple("N", D0.plusDays(6)));
    }
}
