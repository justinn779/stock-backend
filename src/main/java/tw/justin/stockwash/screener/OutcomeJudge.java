package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/** 用下一個交易日的日線和 1 分鐘線，判斷一筆預測的結果。 */
public final class OutcomeJudge {

    /** 收盤集合競價的時間。Yahoo 的分鐘線只到 13:29，這一筆要用交易所收盤價補上。 */
    static final LocalTime CLOSING_AUCTION = LocalTime.of(13, 30);

    public enum Status {
        SUCCESS, FAILED, MISSED, UNDETERMINED
    }

    public enum Reason {
        NO_TRADE, MINUTE_DATA_MISSING, MINUTE_DATA_MISMATCH
    }

    public record DailyBar(BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {
    }

    public record MinuteBar(LocalTime time, BigDecimal high, BigDecimal low) {
    }

    /** 沒有成交時，價格欄位都是 null。 */
    public record Outcome(Status status, Reason reason, DailyBar bar, BigDecimal target, BigDecimal stop,
            LocalTime targetHitAt, LocalTime stopHitAt, BigDecimal openToClosePct) {
    }

    private OutcomeJudge() {
    }

    public static Outcome noTrade() {
        return new Outcome(Status.UNDETERMINED, Reason.NO_TRADE, null, null, null, null, null, null);
    }

    /** 分鐘線一直拿不到，只留下日線的價格。 */
    public static Outcome minuteDataMissing(Direction direction, BigDecimal expectedMovePct, DailyBar bar) {
        return outcome(Status.UNDETERMINED, Reason.MINUTE_DATA_MISSING, direction, expectedMovePct, bar, null, null);
    }

    /** @param minutes 有成交的分鐘，依時間排序，不含收盤集合競價 */
    public static Outcome judge(Direction direction, BigDecimal expectedMovePct, DailyBar bar,
            List<MinuteBar> minutes) {
        BigDecimal target = PriceMath.target(direction, bar.open(), expectedMovePct);
        BigDecimal stop = PriceMath.stop(direction, bar.open(), expectedMovePct);
        List<MinuteBar> all = new ArrayList<>(minutes);
        all.add(new MinuteBar(CLOSING_AUCTION, bar.close(), bar.close()));

        LocalTime targetHitAt = null;
        LocalTime stopHitAt = null;
        for (MinuteBar minute : all) {
            if (targetHitAt == null && PriceMath.hitsTarget(direction, target, minute.high(), minute.low())) {
                targetHitAt = minute.time();
            }
            if (stopHitAt == null && PriceMath.hitsStop(direction, stop, minute.high(), minute.low())) {
                stopHitAt = minute.time();
            }
        }

        boolean sameAsDaily = PriceMath.hitsTarget(direction, target, bar.high(), bar.low()) == (targetHitAt != null)
                && PriceMath.hitsStop(direction, stop, bar.high(), bar.low()) == (stopHitAt != null);
        if (!sameAsDaily) {
            return outcome(Status.UNDETERMINED, Reason.MINUTE_DATA_MISMATCH, direction, expectedMovePct, bar,
                    targetHitAt, stopHitAt);
        }
        Status status = targetHitAt == null && stopHitAt == null ? Status.MISSED
                : targetHitAt != null && (stopHitAt == null || targetHitAt.isBefore(stopHitAt)) ? Status.SUCCESS
                        : Status.FAILED; // 先到停損，或同一分鐘兩者都碰到
        return outcome(status, null, direction, expectedMovePct, bar, targetHitAt, stopHitAt);
    }

    private static Outcome outcome(Status status, Reason reason, Direction direction, BigDecimal expectedMovePct,
            DailyBar bar, LocalTime targetHitAt, LocalTime stopHitAt) {
        BigDecimal openToClose = bar.close().subtract(bar.open()).multiply(BigDecimal.valueOf(100))
                .divide(bar.open(), 4, RoundingMode.HALF_UP);
        return new Outcome(status, reason, bar, PriceMath.target(direction, bar.open(), expectedMovePct),
                PriceMath.stop(direction, bar.open(), expectedMovePct), targetHitAt, stopHitAt, openToClose);
    }
}
