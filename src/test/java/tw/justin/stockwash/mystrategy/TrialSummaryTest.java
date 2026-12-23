package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.mystrategy.TrialEngine.ExitReason;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeRecord;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeStatus;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;

class TrialSummaryTest {

    private static final LocalDate D0 = LocalDate.of(2026, 1, 5);
    private static final BigDecimal COST = new BigDecimal("0.585");

    private static TrialSpec spec(List<Direction> directions) {
        return new TrialSpec(100_000, StrategyParams.V1, directions, TrialSpec.Logic.AND, List.of(), null, null, 5,
                false, false, TrialSpec.Allocation.EQUAL, null, 5, 5, true);
    }

    private static TradeRecord trade(TradeStatus status, String net) {
        return new TradeRecord(D0, Direction.LONG, 1, "2330", BigDecimal.ONE, BigDecimal.ZERO, status, D0, BigDecimal.TEN,
                10L, 100.0, null, null, D0, BigDecimal.TEN, status == TradeStatus.CLOSED ? ExitReason.MAX_HOLDING : null,
                1.0, 1, net == null ? null : new BigDecimal(net), 0.0);
    }

    private static Map<ExitReason, Integer> counts() {
        Map<ExitReason, Integer> m = new EnumMap<>(ExitReason.class);
        for (ExitReason r : ExitReason.values()) {
            m.put(r, 0);
        }
        return m;
    }

    @Test
    void losingStrategyIsReportedAsALoss() {
        TrialEngine.Outcome o = new TrialEngine.Outcome(D0, D0.plusDays(3), 92_000, List.of(trade(TradeStatus.CLOSED,
                "-3"), trade(TradeStatus.CLOSED, "2"), trade(TradeStatus.OPEN, "5")), List.of(
                        new TrialEngine.DailyValue(D0, 100_000, 100_000.0),
                        new TrialEngine.DailyValue(D0.plusDays(1), 110_000, 101_000.0),
                        new TrialEngine.DailyValue(D0.plusDays(2), 88_000, 99_000.0),
                        new TrialEngine.DailyValue(D0.plusDays(3), 92_000, 105_000.0)),
                counts(), 1, 2, 3);
        TrialSummary.Result r = TrialSummary.summarize(o, spec(List.of(Direction.LONG, Direction.SHORT)), COST);
        assertThat(r.finalValue()).isEqualTo(92_000);
        assertThat(r.returnPct()).isEqualTo(-8.0);
        assertThat(r.closedTrades()).isEqualTo(2);
        assertThat(r.openTrades()).isEqualTo(1);
        assertThat(r.successRate()).isEqualTo(50.0);
        assertThat(r.avgNetReturnPct()).isEqualTo(-0.5);
        assertThat(r.maxDrawdownPct()).isEqualTo(20.0);
        assertThat(r.maxDrawdownAmount()).isEqualTo(22_000);
        assertThat(r.benchmark().returnPct()).isEqualTo(5.0);
        assertThat(r.benchmark().maxDrawdownPct()).isEqualTo(1.98);
        assertThat(r.conclusion()).isEqualTo("投入 100,000 元，一年後變成 92,000 元，虧損 8%，比大盤少 13 個百分點。");
        assertThat(r.reminders()).extracting(TrialSummary.Reminder::code).containsExactly("ONE_YEAR_ONLY",
                "RAW_INDICATORS", "FEW_TRADES", "BELOW_MARKET", "SHORT_SELLING", "OPEN_POSITIONS");
        assertThat(r.skipped()).isEqualTo(new TrialSummary.Skipped(1, 2, 3));
        assertThat(r.settings().trialDays()).isEqualTo(3);
        assertThat(r.disclaimer()).contains("不是投資建議");
    }

    @Test
    void noTrades() {
        TrialEngine.Outcome o = new TrialEngine.Outcome(D0, D0.plusDays(1), 100_000, List.of(), List.of(
                new TrialEngine.DailyValue(D0, 100_000, null), new TrialEngine.DailyValue(D0.plusDays(1), 100_000, null)),
                counts(), 0, 0, 0);
        TrialSummary.Result r = TrialSummary.summarize(o, spec(List.of(Direction.LONG)), COST);
        assertThat(r.successRate()).isNull();
        assertThat(r.avgNetReturnPct()).isNull();
        assertThat(r.conclusion()).isEqualTo("這組設定過去一年沒有買進任何股票，100,000 元維持不變。");
        assertThat(r.reminders()).extracting(TrialSummary.Reminder::code).containsExactly("ONE_YEAR_ONLY",
                "RAW_INDICATORS", "NO_TRADES");
        assertThat(r.benchmark().returnPct()).isNull();
    }
}
