package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import tw.justin.stockwash.persistence.PriceHistory;

/** 預計漲跌幅、目標價與停損價的算法。選出的股票和對照組共用，兩邊才能比較。 */
final class PriceMath {

    private static final int ATR_DAYS = 14;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private PriceMath() {
    }

    /**
     * 預計漲跌幅（%）= 0.5 × ATR14 ÷ 收盤價。ATR14 是最近 14 個交易日 True Range 的簡單平均。
     * 保留小數 12 位，目標價和停損價最後才四捨五入；API 只顯示 6 位。
     *
     * @param newestFirst 由新到舊，至少 15 筆（第 14 天需要前一天的收盤價）
     */
    static BigDecimal expectedMovePct(List<PriceHistory> newestFirst) {
        if (newestFirst.size() <= ATR_DAYS) {
            throw new IllegalArgumentException("ATR14 至少需要 15 筆日線");
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < ATR_DAYS; i++) {
            sum = sum.add(trueRange(newestFirst.get(i), newestFirst.get(i + 1).getClosePrice()));
        }
        BigDecimal close = newestFirst.get(0).getClosePrice();
        return sum.multiply(BigDecimal.valueOf(50))
                .divide(close.multiply(BigDecimal.valueOf(ATR_DAYS)), 12, RoundingMode.HALF_UP);
    }

    private static BigDecimal trueRange(PriceHistory bar, BigDecimal previousClose) {
        BigDecimal high = bar.getHighPrice() == null ? bar.getClosePrice() : bar.getHighPrice();
        BigDecimal low = bar.getLowPrice() == null ? bar.getClosePrice() : bar.getLowPrice();
        return high.subtract(low).max(high.subtract(previousClose).abs()).max(low.subtract(previousClose).abs());
    }

    static BigDecimal target(Direction direction, BigDecimal open, BigDecimal expectedMovePct) {
        return shift(open, direction.isLong() ? expectedMovePct : expectedMovePct.negate());
    }

    static BigDecimal stop(Direction direction, BigDecimal open, BigDecimal expectedMovePct) {
        return shift(open, direction.isLong() ? expectedMovePct.negate() : expectedMovePct);
    }

    private static BigDecimal shift(BigDecimal open, BigDecimal pct) {
        return open.add(open.multiply(pct).divide(HUNDRED)).setScale(4, RoundingMode.HALF_UP);
    }

    static boolean hitsTarget(Direction direction, BigDecimal target, BigDecimal high, BigDecimal low) {
        return direction.isLong() ? high.compareTo(target) >= 0 : low.compareTo(target) <= 0;
    }

    static boolean hitsStop(Direction direction, BigDecimal stop, BigDecimal high, BigDecimal low) {
        return direction.isLong() ? low.compareTo(stop) <= 0 : high.compareTo(stop) >= 0;
    }
}
