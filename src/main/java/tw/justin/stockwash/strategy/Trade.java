package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.screener.PriceMath;

/** 回測的一筆交易：下一個交易日開盤進場，碰到停損或目標就出場，都沒碰到則收盤出場。 */
record Trade(LocalDate dataDate, Direction direction, int rank, String code, BigDecimal shortScore,
        BigDecimal midScore, BigDecimal expectedMovePct, LocalDate outcomeDate, Result result) {

    /** 內部計算保留的小數位數。 */
    static final int SCALE = 16;

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    enum Status {
        SUCCESS, FAILED, MISSED,
        /** 下一個交易日沒有成交，不計入。 */
        EXCLUDED
    }

    /** EXCLUDED 時價格與報酬都是 null。 */
    record Result(Status status, BigDecimal open, BigDecimal target, BigDecimal stop, BigDecimal high, BigDecimal low,
            BigDecimal close, BigDecimal netReturnPct) {

        static final Result EXCLUDED = new Result(Status.EXCLUDED, null, null, null, null, null, null, null);
    }

    /** 只有日線，無法知道先碰到哪一個，所以同一天兩者都碰到算失敗。 */
    static Result judge(Direction direction, BigDecimal expectedMovePct, BigDecimal open, BigDecimal high,
            BigDecimal low, BigDecimal close, BigDecimal costPct) {
        BigDecimal target = PriceMath.target(direction, open, expectedMovePct);
        BigDecimal stop = PriceMath.stop(direction, open, expectedMovePct);
        Status status = PriceMath.hitsStop(direction, stop, high, low) ? Status.FAILED
                : PriceMath.hitsTarget(direction, target, high, low) ? Status.SUCCESS : Status.MISSED;
        BigDecimal exit = switch (status) {
            case FAILED -> stop;
            case SUCCESS -> target;
            default -> close;
        };
        BigDecimal gain = direction.isLong() ? exit.subtract(open) : open.subtract(exit);
        BigDecimal netReturn = gain.multiply(HUNDRED).divide(open, SCALE, RoundingMode.HALF_UP).subtract(costPct);
        return new Result(status, open, target, stop, high, low, close, netReturn);
    }
}
