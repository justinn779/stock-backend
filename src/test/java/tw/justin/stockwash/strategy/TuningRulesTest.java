package tw.justin.stockwash.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.market.TwDates;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.screener.ScreenerDtos;
import tw.justin.stockwash.strategy.BacktestCalendar.Period;

/** 每個判斷的邊界。 */
class TuningRulesTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 14);

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    // ---------------------------------------------------------------- 更換條件 ----

    /** 200 筆中成功 success 筆。 */
    private static BacktestStats stats(int trades, int success, String avg, String drawdown, String control) {
        return new BacktestStats(DAY, DAY, DAY, 60, success, trades - success, 0, 0, avg == null ? null : d(avg),
                d(drawdown), control == null ? null : d(control), BigDecimal.ZERO, 1000);
    }

    private static List<Boolean> passed(BacktestStats candidate, BacktestStats current) {
        return AdoptionRule.check(candidate, current, 100).stream().map(AdoptionRule.Check::passed).toList();
    }

    @Test
    void adoptionConditionsUseExactBoundaries() {
        BacktestStats current = stats(200, 100, "0.1", "5", "40");
        assertThat(AdoptionRule.check(current, current, 100)).extracting(AdoptionRule.Check::code)
                .containsExactly(AdoptionRule.Code.values());
        assertThat(passed(stats(200, 100, "0.1000000000000001", "5", "49.9999999999999999"), current))
                .containsExactly(true, true, true, true);
        assertThat(passed(stats(200, 100, "0.1", "5", "49"), current)).as("平均報酬相等不算更好")
                .containsExactly(false, true, true, true);
        assertThat(passed(stats(200, 100, "0.2", "5", "50"), current)).as("和對照組相等不算贏")
                .containsExactly(true, false, true, true);
        assertThat(passed(stats(200, 100, "0.2", "5.0000000000000001", "49"), current)).as("回撤只能相等或更小")
                .containsExactly(true, true, false, true);
        assertThat(passed(stats(100, 50, "0.2", "5", "49"), current)).containsExactly(true, true, true, true);
        assertThat(passed(stats(99, 50, "0.2", "5", "49"), current)).containsExactly(true, true, true, false);
        assertThat(passed(stats(0, 0, null, "0", null), current)).containsExactly(false, false, true, false);
    }

    // ---------------------------------------------------------------- 自動退回 ----

    private static ScreenerDtos.Stats live(int sample, String rate, String control) {
        return new ScreenerDtos.Stats(0, 0, 0, 0, 0, null, null, rate == null ? null : d(rate),
                control == null ? null : d(control), sample, 1000);
    }

    @Test
    void rollsBackOnlyWithEnoughResultsBelowControl() {
        assertThat(StrategyRollback.shouldRollBack(live(49, "10", "20"), 50)).isFalse();
        assertThat(StrategyRollback.shouldRollBack(live(50, "19.9999", "20"), 50)).isTrue();
        assertThat(StrategyRollback.shouldRollBack(live(50, "20", "20.0000"), 50)).as("相等不退回").isFalse();
        assertThat(StrategyRollback.shouldRollBack(live(50, "21", "20"), 50)).isFalse();
        assertThat(StrategyRollback.shouldRollBack(live(50, null, null), 50)).isFalse();
    }

    // ---------------------------------------------------------------- 日期 ----

    @Test
    void tuningAndValidationNeverShareADay() {
        TuningSettings settings = new TuningSettings(250, 60, 300, 100, d("0.585"));
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate date = LocalDate.of(2025, 1, 2); days.size() < settings.requiredDays(); date = date.plusDays(1)) {
            // 農曆年連假 9 天，空的一天必須用交易日計算
            boolean holiday = !date.isBefore(LocalDate.of(2026, 2, 14)) && !date.isAfter(LocalDate.of(2026, 2, 22));
            if (TwDates.isWeekday(date) && !holiday) {
                days.add(date);
            }
        }
        BacktestCalendar calendar = new BacktestCalendar(days, settings);
        assertThat(calendar.to(Period.TUNING) - calendar.from(Period.TUNING)).isEqualTo(189);
        assertThat(calendar.to(Period.VALIDATION) - calendar.from(Period.VALIDATION)).isEqualTo(60);
        assertThat(calendar.to(Period.FULL) - calendar.from(Period.FULL)).isEqualTo(250);
        assertThat(calendar.day(0)).as("第 180 個交易日").isEqualTo(days.get(179));
        assertThat(calendar.outcomeDay(249)).isEqualTo(days.get(429));

        LocalDate lastTuningOutcome = calendar.outcomeDay(calendar.to(Period.TUNING) - 1);
        LocalDate firstValidation = calendar.day(calendar.from(Period.VALIDATION));
        assertThat(lastTuningOutcome).isBefore(firstValidation);
        assertThat(days.indexOf(firstValidation) - days.indexOf(lastTuningOutcome)).isEqualTo(1);
    }

    @Test
    void yieldsToScreenerOnWeekdayNights() {
        assertThat(screenerTime("2026-12-14T21:29")).isFalse(); // 週一
        assertThat(screenerTime("2026-12-14T21:30")).isTrue();
        assertThat(screenerTime("2026-12-15T08:59")).isTrue();
        assertThat(screenerTime("2026-12-15T09:00")).isFalse();
        assertThat(screenerTime("2026-12-19T08:59")).as("週五晚上到週六早上").isTrue();
        assertThat(screenerTime("2026-12-19T22:00")).isFalse();
        assertThat(screenerTime("2026-12-20T08:00")).isFalse();
        assertThat(screenerTime("2026-12-21T08:00")).as("前一晚是週日").isFalse();
    }

    private static boolean screenerTime(String taipei) {
        return TuningRunService.isScreenerTime(ZonedDateTime.of(java.time.LocalDateTime.parse(taipei),
                ClockConfig.TAIPEI));
    }

    // ---------------------------------------------------------------- 候選 ----

    private static StrategyParams params(int rsi, int macd, int ma5, String technical, String threshold) {
        return new StrategyParams(rsi, macd, ma5, d(technical), d(threshold));
    }

    private static List<String> changes(StrategyParams base, StrategyParams... existing) {
        return CandidateGenerator.generate(base, List.of(existing)).stream()
                .map(CandidateGenerator.Candidate::changeSummary).toList();
    }

    @Test
    void candidatesChangeOneParameterInFixedOrder() {
        assertThat(changes(StrategyParams.V1, StrategyParams.V1)).containsExactly("RSI 權重 2 → 1", "RSI 權重 2 → 3",
                "MACD 權重 2 → 1", "MACD 權重 2 → 3", "MA5 權重 2 → 1", "MA5 權重 2 → 3",
                "技術面權重 0.50 → 0.40（籌碼面 0.30 → 0.40）", "技術面權重 0.50 → 0.60（籌碼面 0.30 → 0.20）",
                "入選最低分數 0.30 → 0.25", "入選最低分數 0.30 → 0.35");
    }

    @Test
    void candidatesStayInRangeAndSkipExistingVersions() {
        assertThat(changes(params(0, 4, 2, "0.70", "0.25"))).containsExactly("RSI 權重 0 → 1", "MACD 權重 4 → 3",
                "MA5 權重 2 → 1", "MA5 權重 2 → 3", "技術面權重 0.70 → 0.60（籌碼面 0.10 → 0.20）",
                "入選最低分數 0.25 → 0.30");
        assertThat(changes(params(1, 0, 0, "0.20", "0.45"))).as("三個權重不能全部是 0；(2,0,0) 和 (1,0,0) 相同")
                .containsExactly("MACD 權重 0 → 1", "MA5 權重 0 → 1", "技術面權重 0.20 → 0.30（籌碼面 0.60 → 0.50）",
                        "入選最低分數 0.45 → 0.40");
        // 剛退回的版本，以及三個權重同比例的版本，都不能再被換上
        assertThat(changes(StrategyParams.V1, params(2, 3, 2, "0.50", "0.30"), params(1, 1, 1, "0.50", "0.35")))
                .hasSize(8).doesNotContain("MACD 權重 2 → 3", "入選最低分數 0.30 → 0.35");
    }

    // ---------------------------------------------------------------- 單筆結果 ----

    private static Trade.Result judge(Direction direction, String high, String low, String close) {
        // 開盤 100、預計 2%：偏多目標 102、停損 98；偏空目標 98、停損 102
        return Trade.judge(direction, d("2"), d("100"), d(high), d(low), d(close), d("0.585"));
    }

    @Test
    void judgesTradesFromDailyBars() {
        Trade.Result success = judge(Direction.LONG, "102", "98.01", "101");
        assertThat(success.status()).isEqualTo(Trade.Status.SUCCESS);
        assertThat(success.netReturnPct()).isEqualByComparingTo("1.415");
        Trade.Result both = judge(Direction.LONG, "103", "98", "103");
        assertThat(both.status()).as("同一天兩者都碰到").isEqualTo(Trade.Status.FAILED);
        assertThat(both.netReturnPct()).isEqualByComparingTo("-2.585");
        Trade.Result missed = judge(Direction.SHORT, "100.5", "98.5", "99");
        assertThat(missed.status()).isEqualTo(Trade.Status.MISSED);
        assertThat(missed.netReturnPct()).as("偏空時下跌是賺").isEqualByComparingTo("0.415");
        assertThat(judge(Direction.SHORT, "100.5", "98", "99").netReturnPct()).isEqualByComparingTo("1.415");
        assertThat(judge(Direction.SHORT, "102", "97", "97").netReturnPct()).isEqualByComparingTo("-2.585");
    }
}
