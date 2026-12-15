package tw.justin.stockwash.screener;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.persistence.PriceHistory;

/** 驗收條件 A6：目標價、停損價、到達時間和各種結果。開盤 100、預計 2%，所以界線是 102 與 98。 */
class OutcomeJudgeTest {

    private static final BigDecimal MOVE = new BigDecimal("2");

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    private static OutcomeJudge.DailyBar day(String high, String low, String close) {
        return new OutcomeJudge.DailyBar(n("100"), n(high), n(low), n(close));
    }

    private static OutcomeJudge.MinuteBar minute(String time, String high, String low) {
        return new OutcomeJudge.MinuteBar(LocalTime.parse(time), n(high), n(low));
    }

    private static void assertOutcome(OutcomeJudge.Outcome o, OutcomeJudge.Status status, OutcomeJudge.Reason reason,
            String targetHitAt, String stopHitAt) {
        assertThat(o.status()).isEqualTo(status);
        assertThat(o.reason()).isEqualTo(reason);
        assertThat(o.targetHitAt()).isEqualTo(targetHitAt == null ? null : LocalTime.parse(targetHitAt));
        assertThat(o.stopHitAt()).isEqualTo(stopHitAt == null ? null : LocalTime.parse(stopHitAt));
    }

    @Test
    void targetFirstIsSuccess() {
        OutcomeJudge.Outcome o = OutcomeJudge.judge(Direction.LONG, MOVE, day("102", "97", "98"),
                List.of(minute("09:00", "101", "99"), minute("09:05", "102", "100"), minute("10:00", "99", "97")));
        assertOutcome(o, OutcomeJudge.Status.SUCCESS, null, "09:05", "10:00");
        assertThat(o.target()).isEqualByComparingTo("102");
        assertThat(o.stop()).isEqualByComparingTo("98");
        assertThat(o.openToClosePct()).isEqualByComparingTo("-2");
    }

    @Test
    void shortUsesOppositeSides() {
        OutcomeJudge.Outcome o = OutcomeJudge.judge(Direction.SHORT, MOVE, day("101", "98", "99"),
                List.of(minute("09:00", "101", "99"), minute("11:30", "99", "98")));
        assertOutcome(o, OutcomeJudge.Status.SUCCESS, null, "11:30", null);
        assertThat(o.target()).isEqualByComparingTo("98");
        assertThat(o.stop()).isEqualByComparingTo("102");

        assertOutcome(OutcomeJudge.judge(Direction.SHORT, MOVE, day("102", "99", "100"),
                List.of(minute("09:01", "102", "99"))), OutcomeJudge.Status.FAILED, null, null, "09:01");
    }

    @Test
    void stopFirstOrSameMinuteIsFailed() {
        assertOutcome(
                OutcomeJudge.judge(Direction.LONG, MOVE, day("103", "97", "100"),
                        List.of(minute("09:01", "100", "97"), minute("09:02", "103", "99"))),
                OutcomeJudge.Status.FAILED, null, "09:02", "09:01");
        assertOutcome(OutcomeJudge.judge(Direction.LONG, MOVE, day("103", "97", "100"),
                List.of(minute("09:01", "103", "97"))), OutcomeJudge.Status.FAILED, null, "09:01", "09:01");
    }

    @Test
    void neitherIsMissed() {
        assertOutcome(OutcomeJudge.judge(Direction.LONG, MOVE, day("101.99", "98.01", "101"),
                List.of(minute("09:01", "101.99", "98.01"))), OutcomeJudge.Status.MISSED, null, null, null);
    }

    @Test
    void closingAuctionCountsAs1330() {
        assertOutcome(OutcomeJudge.judge(Direction.LONG, MOVE, day("102.5", "99", "102.5"),
                List.of(minute("13:24", "101", "99"))), OutcomeJudge.Status.SUCCESS, null, "13:30", null);
    }

    @Test
    void minuteAndDailyMustAgree() {
        assertOutcome(OutcomeJudge.judge(Direction.LONG, MOVE, day("103", "99", "100"),
                List.of(minute("09:01", "101", "99"))), OutcomeJudge.Status.UNDETERMINED,
                OutcomeJudge.Reason.MINUTE_DATA_MISMATCH, null, null);
        assertOutcome(OutcomeJudge.judge(Direction.LONG, MOVE, day("101", "99", "100"),
                List.of(minute("09:01", "102", "99"))), OutcomeJudge.Status.UNDETERMINED,
                OutcomeJudge.Reason.MINUTE_DATA_MISMATCH, "09:01", null);
    }

    @Test
    void undeterminedWithoutTradeOrMinutes() {
        assertOutcome(OutcomeJudge.noTrade(), OutcomeJudge.Status.UNDETERMINED, OutcomeJudge.Reason.NO_TRADE, null,
                null);
        OutcomeJudge.Outcome missing = OutcomeJudge.minuteDataMissing(Direction.LONG, MOVE, day("103", "97", "101"));
        assertOutcome(missing, OutcomeJudge.Status.UNDETERMINED, OutcomeJudge.Reason.MINUTE_DATA_MISSING, null, null);
        assertThat(missing.target()).isEqualByComparingTo("102");
    }

    /** 每天高低差 3，除了一天跳空（前收 100 → 低 110、高 113，TR=13）：ATR = (13×3 + 13) ÷ 14 = 52/14。 */
    @Test
    void expectedMoveIsHalfAtrAndTargetRoundsOnlyOnce() {
        List<PriceHistory> newestFirst = new ArrayList<>(Collections.nCopies(14, bar("113", "110", "111")));
        newestFirst.add(bar("101", "98", "100"));
        BigDecimal pct = PriceMath.expectedMovePct(newestFirst);
        // 0.5 × 52/14 ÷ 111 × 100
        assertThat(pct).isEqualByComparingTo("1.673101673102");
        // 333.5 × (1 + 1.673101673102%) = 339.07979407979…
        assertThat(PriceMath.target(Direction.LONG, n("333.5"), pct)).isEqualTo(n("339.0798"));
        assertThat(PriceMath.stop(Direction.LONG, n("333.5"), pct)).isEqualTo(n("327.9202"));
    }

    private static PriceHistory bar(String high, String low, String close) {
        return new PriceHistory("1001", LocalDate.EPOCH, n(close), n(high), n(low), n(close), 1L, Instant.EPOCH);
    }

    /** 2026-12-14 環球晶的真實分鐘線：270 根，其中 5 根是空值（13:25 以後沒有逐筆成交）。 */
    @Test
    void parsesRealYahooResponse() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        LocalDate date = LocalDate.of(2026, 12, 14);
        List<OutcomeJudge.MinuteBar> bars = YahooMinuteClient
                .parse(mapper.readTree(getClass().getResourceAsStream("/market/yahoo.json")), date);
        assertThat(bars).hasSize(265);
        assertThat(bars.get(0).time()).isEqualTo(LocalTime.of(9, 0));
        // 和交易所日線的最高 531、最低 489 一致
        assertThat(bars.stream().map(OutcomeJudge.MinuteBar::high).max(BigDecimal::compareTo)).contains(n("531.00"));
        assertThat(bars.stream().map(OutcomeJudge.MinuteBar::low).min(BigDecimal::compareTo)).contains(n("489.00"));

        assertThat(YahooMinuteClient.parse(
                mapper.readTree(getClass().getResourceAsStream("/market/yahoo_none.json")), date)).isEmpty();
    }
}
