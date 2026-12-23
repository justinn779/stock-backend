package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tw.justin.stockwash.mystrategy.TrialEngine.ExitReason;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeRecord;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeStatus;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;

/** 逐筆手算。分數用 v1 權重：子訊號都是 1 時短期分數 0.8，都是 −1 時 −0.8。成本 0.585%。 */
class TrialEngineTest {

    private static final BigDecimal COST = new BigDecimal("0.585");
    private static final LocalDate D0 = LocalDate.of(2026, 6, 1);

    /** 一天的快照：入選的股票與日線。 */
    private static final class Day {
        final List<DailySnapshot.Stock> stocks = new ArrayList<>();
        final List<DailySnapshot.Bar> bars = new ArrayList<>();

        Day pick(String code, int signal) {
            stocks.add(new DailySnapshot.Stock(code, true, signal, signal, signal, signal, BigDecimal.ZERO,
                    BigDecimal.ZERO, new BigDecimal("2.000000000000"), DailySnapshot.noValues()));
            return this;
        }

        Day bar(String code, String open, String high, String low, String close) {
            bars.add(new DailySnapshot.Bar(code, new BigDecimal(open), new BigDecimal(high), new BigDecimal(low),
                    new BigDecimal(close)));
            return this;
        }

        Day flat(String code, String price) {
            return bar(code, price, price, price, price);
        }
    }

    private static List<DailySnapshot> snapshots(Day... days) {
        List<DailySnapshot> list = new ArrayList<>();
        for (int i = 0; i < days.length; i++) {
            list.add(new DailySnapshot(D0.plusDays(i), days[i].stocks, days[i].bars));
        }
        return list;
    }

    private static TrialSpec.ExitRule pct(String value) {
        return new TrialSpec.ExitRule(TrialSpec.ExitMode.PCT, new BigDecimal(value));
    }

    private record Builder(long principal, List<Direction> directions, TrialSpec.ExitRule tp, TrialSpec.ExitRule sl,
            int holdDays, boolean weakens, TrialSpec.Allocation allocation, Long fixed, int maxPositions, boolean skipLocked,
            List<TrialSpec.Condition> conditions) {

        static Builder of() {
            return new Builder(1_000_000, List.of(Direction.LONG), null, null, 1, false, TrialSpec.Allocation.EQUAL,
                    null, 10, true, List.of());
        }

        Builder exits(TrialSpec.ExitRule t, TrialSpec.ExitRule s) {
            return new Builder(principal, directions, t, s, holdDays, weakens, allocation, fixed, maxPositions, skipLocked,
                    conditions);
        }

        Builder hold(int days) {
            return new Builder(principal, directions, tp, sl, days, weakens, allocation, fixed, maxPositions, skipLocked,
                    conditions);
        }

        Builder weak() {
            return new Builder(principal, directions, tp, sl, holdDays, true, allocation, fixed, maxPositions, skipLocked,
                    conditions);
        }

        Builder both() {
            return new Builder(principal, List.of(Direction.LONG, Direction.SHORT), tp, sl, holdDays, weakens, allocation,
                    fixed, maxPositions, skipLocked, conditions);
        }

        Builder money(long p, TrialSpec.Allocation a, Long f, int max) {
            return new Builder(p, directions, tp, sl, holdDays, weakens, a, f, max, skipLocked, conditions);
        }

        Builder conditions(TrialSpec.Condition... c) {
            return new Builder(principal, directions, tp, sl, holdDays, weakens, allocation, fixed, maxPositions, skipLocked,
                    List.of(c));
        }

        TrialSpec spec() {
            return new TrialSpec(principal, StrategyParams.V1, directions, TrialSpec.Logic.AND, conditions, tp, sl,
                    holdDays, weakens, false, allocation, fixed, maxPositions, 5, skipLocked);
        }
    }

    private static TrialEngine.Outcome run(Builder b, List<CorporateEvent> events, Day... days) {
        return TrialEngine.run(snapshots(days), new AdjustmentFactors(events), Map.of(), COST, b.spec(), () -> false);
    }

    private static TrialEngine.Outcome run(Builder b, Day... days) {
        return run(b, List.of(), days);
    }

    private static TradeRecord only(TrialEngine.Outcome o) {
        assertThat(o.trades()).hasSize(1);
        return o.trades().get(0);
    }

    @Test
    void takeProfitIntraday() {
        TradeRecord t = only(run(Builder.of().exits(pct("5"), null).hold(3), new Day().pick("A", 1).flat("A", "99"),
                new Day().bar("A", "100", "106", "99", "104"), new Day().flat("A", "104")));
        assertThat(t.exitReason()).isEqualTo(ExitReason.TAKE_PROFIT);
        assertThat(t.targetPrice()).isEqualByComparingTo("105");
        assertThat(t.exitPrice()).isEqualByComparingTo("105");
        assertThat(t.netReturnPct()).isEqualByComparingTo("4.415");
        assertThat(t.holdingDays()).isEqualTo(1);
    }

    @Test
    void bothHitSameDayCountsAsStop() {
        TradeRecord t = only(run(Builder.of().exits(pct("5"), pct("3")).hold(3), new Day().pick("A", 1).flat("A", "99"),
                new Day().bar("A", "100", "106", "96", "104"), new Day().flat("A", "104")));
        assertThat(t.exitReason()).isEqualTo(ExitReason.STOP_LOSS);
        assertThat(t.exitPrice()).isEqualByComparingTo("97");
        assertThat(t.netReturnPct()).isEqualByComparingTo("-3.585");
    }

    @Test
    void gapThroughStopUsesOpen() {
        TradeRecord t = only(run(Builder.of().exits(null, pct("5")).hold(3), new Day().pick("A", 1).flat("A", "99"),
                new Day().bar("A", "100", "101", "99", "100"), new Day().bar("A", "90", "92", "88", "91"),
                new Day().flat("A", "91")));
        assertThat(t.exitReason()).isEqualTo(ExitReason.STOP_LOSS);
        assertThat(t.exitDate()).isEqualTo(D0.plusDays(2));
        assertThat(t.exitPrice()).isEqualByComparingTo("90");
        assertThat(t.holdingDays()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({ "1,1,101", "2,2,102", "60,60,160" })
    void holdingDaysBoundary(int hold, int expectedDays, String exit) {
        Day[] days = new Day[62];
        days[0] = new Day().pick("A", 1).flat("A", "99");
        for (int i = 1; i < 62; i++) {
            days[i] = new Day().bar("A", "100", String.valueOf(100 + i), "99", String.valueOf(100 + i));
        }
        TradeRecord t = only(run(Builder.of().hold(hold), days));
        assertThat(t.exitReason()).isEqualTo(ExitReason.MAX_HOLDING);
        assertThat(t.holdingDays()).isEqualTo(expectedDays);
        assertThat(t.exitPrice()).isEqualByComparingTo(exit);
        assertThat(t.exitDate()).isEqualTo(D0.plusDays(expectedDays));
    }

    @Test
    void scoreWeakensSellsAtNextOpenAndAlreadyHeldIsSkipped() {
        TrialEngine.Outcome o = run(Builder.of().hold(10).weak(), new Day().pick("A", 1).flat("A", "99"),
                new Day().pick("A", -1).bar("A", "100", "101", "99", "100"), new Day().bar("A", "98", "99", "97", "97"),
                new Day().flat("A", "97"));
        TradeRecord t = only(o);
        assertThat(t.exitReason()).isEqualTo(ExitReason.SCORE_WEAK);
        assertThat(t.exitPrice()).isEqualByComparingTo("98");
        assertThat(o.exitCounts().get(ExitReason.SCORE_WEAK)).isEqualTo(1);
    }

    @Test
    void shortSideAndOrdering() {
        TrialEngine.Outcome o = run(Builder.of().both(), new Day().pick("A", 1).pick("B", -1).flat("A", "99")
                .flat("B", "99"), new Day().bar("A", "100", "100", "100", "100").bar("B", "100", "101", "89", "90"));
        assertThat(o.trades()).extracting(TradeRecord::direction).containsExactly(Direction.LONG, Direction.SHORT);
        assertThat(o.trades().get(1).netReturnPct()).isEqualByComparingTo("9.415");
    }

    @Test
    void dividendAfterBuyDayIsAdjustedButNotOnBuyDay() {
        // A 第 2 天除息 5 元（100 → 95），B 沒有事件、股價相同
        List<CorporateEvent> events = List.of(
                new CorporateEvent("A", D0.plusDays(2), EventType.DIVIDEND, new BigDecimal("100"), new BigDecimal("95")),
                new CorporateEvent("B", D0.plusDays(1), EventType.DIVIDEND, new BigDecimal("100"), new BigDecimal("95")));
        TrialEngine.Outcome o = run(Builder.of().both().hold(2), events,
                new Day().pick("A", 1).pick("C", 1).flat("A", "99").flat("C", "99"),
                new Day().flat("A", "100").flat("C", "100"), new Day().flat("A", "95").flat("C", "95"));
        TradeRecord a = o.trades().stream().filter(t -> t.code().equals("A")).findFirst().orElseThrow();
        TradeRecord c = o.trades().stream().filter(t -> t.code().equals("C")).findFirst().orElseThrow();
        assertThat(a.netReturnPct()).isEqualByComparingTo("-0.585");
        assertThat(a.adjustmentFactor()).isCloseTo(100.0 / 95, org.assertj.core.data.Offset.offset(1e-12));
        assertThat(a.exitPrice()).isEqualByComparingTo("95");
        assertThat(c.netReturnPct()).isEqualByComparingTo("-5.585");
        assertThat(c.adjustmentFactor()).isEqualTo(1.0);
    }

    @Test
    void limitLockedCannotBuyUnlessDisabled() {
        Day d0 = new Day().pick("A", 1).flat("A", "100");
        Day d1 = new Day().flat("A", "110");
        TradeRecord locked = only(run(Builder.of(), d0, d1));
        assertThat(locked.status()).isEqualTo(TradeStatus.LIMIT_LOCKED);
        Builder off = new Builder(1_000_000, List.of(Direction.LONG), null, null, 1, false, TrialSpec.Allocation.EQUAL,
                null, 10, false, List.of());
        assertThat(only(run(off, d0, d1)).status()).isEqualTo(TradeStatus.CLOSED);
    }

    @Test
    void limitDownLockDelaysTheSale() {
        TradeRecord t = only(run(Builder.of().hold(1), new Day().pick("A", 1).flat("A", "99"),
                new Day().bar("A", "100", "100", "90", "90"), new Day().flat("A", "81"), new Day().bar("A", "80", "82",
                        "79", "81")));
        assertThat(t.exitDate()).isEqualTo(D0.plusDays(1)); // 買進當天不是一價，正常收盤賣
        TradeRecord delayed = only(run(Builder.of().hold(2), new Day().pick("A", 1).flat("A", "99"),
                new Day().bar("A", "100", "100", "90", "90"), new Day().flat("A", "81"), new Day().bar("A", "80", "82",
                        "79", "81")));
        assertThat(delayed.exitDate()).isEqualTo(D0.plusDays(3));
        assertThat(delayed.exitPrice()).isEqualByComparingTo("80");
        assertThat(delayed.exitReason()).isEqualTo(ExitReason.MAX_HOLDING);
    }

    @Test
    void suspensionCountsDaysAndNoTradeOnEntryIsListed() {
        TradeRecord suspended = only(run(Builder.of().hold(2), new Day().pick("A", 1).flat("A", "99"),
                new Day().bar("A", "100", "101", "99", "100"), new Day(), new Day().bar("A", "103", "104", "102", "104"),
                new Day().flat("B", "1")));
        assertThat(suspended.exitDate()).isEqualTo(D0.plusDays(3));
        assertThat(suspended.exitPrice()).isEqualByComparingTo("103");
        TradeRecord noTrade = only(run(Builder.of(), new Day().pick("A", 1).flat("A", "99"), new Day().flat("B", "1")));
        assertThat(noTrade.status()).isEqualTo(TradeStatus.NO_TRADE);
    }

    @Test
    void delistedSellsAtLastClose() {
        TradeRecord t = only(run(Builder.of().hold(10), new Day().pick("A", 1).flat("A", "99"),
                new Day().bar("A", "100", "101", "99", "100"), new Day().bar("A", "100", "101", "95", "96"),
                new Day().flat("B", "1"), new Day().flat("B", "1")));
        assertThat(t.exitReason()).isEqualTo(ExitReason.DELISTED);
        assertThat(t.exitDate()).isEqualTo(D0.plusDays(2));
        assertThat(t.exitPrice()).isEqualByComparingTo("96");
    }

    @Test
    void equalAllocationFloorsShares() {
        TrialEngine.Outcome o = run(Builder.of().money(100_000, TrialSpec.Allocation.EQUAL, null, 2),
                new Day().pick("A", 1).pick("B", 1).flat("A", "290").flat("B", "290"),
                new Day().bar("A", "300", "301", "299", "300").bar("B", "300", "301", "299", "300"));
        assertThat(o.trades()).extracting(TradeRecord::shares).containsExactly(166L, 166L);
        assertThat(o.trades()).extracting(TradeRecord::amount).containsExactly(49_800.0, 49_800.0);
    }

    @Test
    void scoreWeightedUsesRelativeScores() {
        // A 分數 0.8，B 只有子訊號 1 而籌碼 0：0.5；平均 0.65
        Day d0 = new Day().pick("A", 1).flat("A", "99").flat("B", "99");
        d0.stocks.add(new DailySnapshot.Stock("B", true, 1, 1, 1, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("2"), DailySnapshot.noValues()));
        TrialEngine.Outcome o = run(Builder.of().money(100_000, TrialSpec.Allocation.SCORE_WEIGHTED, null, 2), d0,
                new Day().flat("A", "1").flat("B", "1").bar("A", "1", "2", "1", "1").bar("B", "1", "2", "1", "1"));
        assertThat(o.trades()).extracting(TradeRecord::shares).containsExactly(61_538L, 38_461L);
    }

    @Test
    void notEnoughCashBuysWithWhatIsLeftThenSkips() {
        TrialEngine.Outcome o = run(Builder.of().money(10_000, TrialSpec.Allocation.FIXED, 6_000L, 5),
                new Day().pick("A", 1).pick("B", 1).pick("C", 1).pick("D", 1).flat("A", "9").flat("B", "9")
                        .flat("C", "9").flat("D", "9"),
                new Day().bar("A", "10", "11", "9", "10").bar("B", "10", "11", "9", "10").bar("C", "10", "11", "9", "10")
                        .bar("D", "20000", "20001", "19999", "20000"));
        assertThat(o.trades()).extracting(TradeRecord::code, TradeRecord::status, TradeRecord::shares).containsExactly(
                org.assertj.core.groups.Tuple.tuple("A", TradeStatus.CLOSED, 600L),
                org.assertj.core.groups.Tuple.tuple("B", TradeStatus.CLOSED, 400L),
                org.assertj.core.groups.Tuple.tuple("C", TradeStatus.NO_CASH, null),
                org.assertj.core.groups.Tuple.tuple("D", TradeStatus.NO_CASH, null));
        assertThat(o.noCash()).isEqualTo(2);
    }

    @Test
    void maxPositionsStopsBuyingAndUnboughtAreNotListed() {
        TrialEngine.Outcome o = run(Builder.of().money(100_000, TrialSpec.Allocation.EQUAL, null, 1),
                new Day().pick("A", 1).pick("B", 1).flat("A", "9").flat("B", "9"),
                new Day().bar("A", "10", "11", "9", "10").bar("B", "10", "11", "9", "10"));
        assertThat(o.trades()).extracting(TradeRecord::code).containsExactly("A");
    }

    @Test
    void totalIsCashPlusHoldingsAndNeverNegative() {
        TrialEngine.Outcome o = run(Builder.of().money(100_000, TrialSpec.Allocation.EQUAL, null, 2).hold(3),
                new Day().pick("A", 1).pick("B", 1).flat("A", "99").flat("B", "99"),
                new Day().bar("A", "100", "101", "99", "100").bar("B", "100", "101", "99", "100"),
                new Day().bar("A", "300", "301", "299", "300").bar("B", "1", "1", "0.5", "0.5"),
                new Day().bar("A", "300", "301", "299", "300").bar("B", "1", "1", "0.5", "0.5"));
        assertThat(o.daily()).allSatisfy(d -> assertThat(d.value()).isNotNegative());
        // 兩檔都在第 3 天收盤賣出；最後的總資產 = 現金
        double expected = 0;
        for (TradeRecord t : o.trades()) {
            expected += t.amount() + t.profit();
        }
        double leftover = 100_000 - o.trades().stream().mapToDouble(TradeRecord::amount).sum();
        assertThat(o.finalValue()).isCloseTo(expected + leftover, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(o.daily().get(0).value()).isEqualTo(100_000);
    }

    @Test
    void conditionsFilterBeforeRanking() {
        Day d0 = new Day().flat("A", "99").flat("B", "99");
        double[] high = DailySnapshot.noValues();
        high[SnapshotValue.RSI14.ordinal()] = 70;
        double[] low = DailySnapshot.noValues();
        low[SnapshotValue.RSI14.ordinal()] = 69.9999;
        d0.stocks.add(new DailySnapshot.Stock("A", true, 1, 1, 1, 1, BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("2"), high));
        d0.stocks.add(new DailySnapshot.Stock("B", true, 1, 1, 1, 1, BigDecimal.ONE, BigDecimal.ZERO,
                new BigDecimal("2"), low));
        TrialEngine.Outcome o = run(Builder.of().conditions(new TrialSpec.Condition(ConditionKey.RSI14,
                TrialSpec.Operator.GTE, new BigDecimal("70"))), d0,
                new Day().bar("A", "100", "101", "99", "100").bar("B", "100", "101", "99", "100"));
        assertThat(o.trades()).extracting(TradeRecord::code).containsExactly("A");
    }

    @ParameterizedTest
    @CsvSource({ "GT,false", "GTE,true", "LT,false", "LTE,true" })
    void operatorsAtEquality(TrialSpec.Operator op, boolean expected) {
        assertThat(op.test(70.0, 70.0)).isEqualTo(expected);
        assertThat(op.test(Double.NaN, 70.0)).isFalse();
    }

    @Test
    void needsTwoDaysAndCanBeCancelled() {
        assertThatThrownBy(() -> run(Builder.of(), new Day())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TrialEngine.run(snapshots(new Day(), new Day()), new AdjustmentFactors(List.of()),
                new HashMap<>(), COST, Builder.of().spec(), () -> true))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
    }
}
