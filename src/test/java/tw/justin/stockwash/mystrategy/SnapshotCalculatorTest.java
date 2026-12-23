package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.PriceHistory;

class SnapshotCalculatorTest {

    private static final LocalDate START = LocalDate.of(2026, 6, 1);

    /** 每天一列（測試不在意週末），收盤價每天加 step。 */
    private static List<SnapshotCalculator.Bar> bars(String code, int days, double first, double step, long turnover) {
        List<SnapshotCalculator.Bar> list = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            BigDecimal close = BigDecimal.valueOf(first + step * i).setScale(2, java.math.RoundingMode.HALF_UP);
            list.add(new SnapshotCalculator.Bar(new PriceHistory(code, START.plusDays(i), close, close.add(BigDecimal.ONE),
                    close.subtract(BigDecimal.ONE), close, 1000L, Instant.EPOCH), turnover));
        }
        return list;
    }

    private static List<ChipMetric> chips(String code, int days, long net) {
        List<ChipMetric> list = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            list.add(new ChipMetric(code, START.plusDays(i), null, null, null, net, null, null, null, null, Instant.EPOCH));
        }
        return list;
    }

    @Test
    void keepsEligibleAndRecentlyEligibleButBarsForEveryTradedStock() {
        LocalDate day = START.plusDays(69);
        Map<String, List<SnapshotCalculator.Bar>> bars = Map.of(
                "2330", bars("2330", 70, 100, 1, 2_000_000_000L),
                "1101", bars("1101", 70, 50, 0.1, 1_000L),
                "9999", bars("9999", 70, 30, 0.1, 1_000L));
        DailySnapshot s = SnapshotCalculator.calculate(day, day.minusDays(19), bars,
                Map.of("2330", chips("2330", 70, 5_000_000L)), Set.of("1101"));
        assertThat(s.stocks()).extracting(DailySnapshot.Stock::code).containsExactly("1101", "2330");
        assertThat(s.stocks()).filteredOn(DailySnapshot.Stock::eligible).extracting(DailySnapshot.Stock::code)
                .containsExactly("2330");
        assertThat(s.bars()).extracting(DailySnapshot.Bar::code).containsExactly("1101", "2330", "9999");
        DailySnapshot.Stock tsmc = s.stocks().get(1);
        assertThat(tsmc.chip()).isEqualTo(1);
        assertThat(tsmc.expectedMovePct()).isPositive();
        // 一路上漲：收盤價在均線之上、RSI 100、法人當天買超、前一日收盤少 1 元
        assertThat(tsmc.value(SnapshotValue.VS_MA5)).isEqualTo(2.0);
        assertThat(tsmc.value(SnapshotValue.VS_MA10)).isEqualTo(4.5);
        assertThat(tsmc.value(SnapshotValue.RSI14)).isEqualTo(100.0);
        assertThat(tsmc.value(SnapshotValue.INSTITUTIONAL_NET)).isEqualTo(5_000_000);
        assertThat(tsmc.value(SnapshotValue.FOREIGN_NET)).isNaN();
        assertThat(tsmc.value(SnapshotValue.PREV_CLOSE)).isEqualTo(168.0);
        assertThat(tsmc.value(SnapshotValue.VOLUME_RATIO)).isEqualTo(1.0);
        assertThat(tsmc.value(SnapshotValue.TECHNICAL_MID)).isEqualTo(0.6667);
        assertThat(s.stocks().get(0).value(SnapshotValue.INSTITUTIONAL_NET)).isNaN();
    }

    @Test
    void laterDataDoesNotChangeTheSnapshot() {
        LocalDate day = START.plusDays(69);
        Map<String, List<SnapshotCalculator.Bar>> before = Map.of("2330", bars("2330", 70, 100, 1, 2_000_000_000L));
        Map<String, List<ChipMetric>> chipsBefore = Map.of("2330", chips("2330", 70, 5_000_000L));
        byte[] first = SnapshotCalculator.calculate(day, day.minusDays(19), before, chipsBefore, Set.of()).encode();

        Map<String, List<SnapshotCalculator.Bar>> after = new HashMap<>();
        List<SnapshotCalculator.Bar> extended = new ArrayList<>(bars("2330", 70, 100, 1, 2_000_000_000L));
        extended.addAll(bars("2330", 80, 9000, -50, 9_000_000_000L).subList(70, 80)); // 之後的極端股價
        after.put("2330", extended);
        List<ChipMetric> moreChips = new ArrayList<>(chips("2330", 70, 5_000_000L));
        moreChips.addAll(chips("2330", 80, -99_000_000L).subList(70, 80));
        byte[] second = SnapshotCalculator.calculate(day, day.minusDays(19), after, Map.of("2330", moreChips), Set.of())
                .encode();
        assertThat(second).isEqualTo(first);
    }

    @Test
    void stockWithoutTradeThatDayIsSkipped() {
        LocalDate day = START.plusDays(75);
        DailySnapshot s = SnapshotCalculator.calculate(day, day.minusDays(19),
                Map.of("2330", bars("2330", 70, 100, 1, 2_000_000_000L)), Map.of(), Set.of("2330"));
        assertThat(s.stocks()).isEmpty();
        assertThat(s.bars()).isEmpty();
    }
}
