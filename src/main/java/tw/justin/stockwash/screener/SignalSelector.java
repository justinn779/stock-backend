package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.scoring.DimensionScore;

/** 從通過成交金額與歷史天數條件的股票裡，選出偏多、偏空各最多 5 檔。 */
public final class SignalSelector {

    public static final int MAX_PER_DIRECTION = 5;

    /** 排序需要的資料。 */
    public interface Ranked {
        String code();

        BigDecimal shortScore();

        BigDecimal midScore();

        BigDecimal institutionalRatio();
    }

    /**
     * @param institutionalRatio 三大法人買賣超股數 × 收盤價 ÷ 成交金額
     * @param dimensions         短期的四個面向
     */
    public record Candidate(String code, String name, Exchange exchange, BigDecimal close, BigDecimal shortScore,
            BigDecimal midScore, BigDecimal institutionalRatio, List<DimensionScore> dimensions,
            BigDecimal expectedMovePct) implements Ranked {
    }

    private SignalSelector() {
    }

    /**
     * 不足 5 檔就回傳實際的檔數，不硬湊。
     *
     * @param threshold 策略的進榜門檻，短期分數要大於它（偏空是小於它的負值）
     */
    public static <T extends Ranked> List<T> select(Direction direction, List<T> candidates, BigDecimal threshold) {
        return select(direction, candidates, threshold, MAX_PER_DIRECTION);
    }

    /** 同上，最多 {@code limit} 檔（007 我的策略可以設定 1～10）。 */
    public static <T extends Ranked> List<T> select(Direction direction, List<T> candidates, BigDecimal threshold,
            int limit) {
        Comparator<T> byScore = Comparator.<T, BigDecimal>comparing(Ranked::shortScore)
                .thenComparing(Ranked::midScore)
                .thenComparing(Ranked::institutionalRatio);
        if (direction.isLong()) {
            byScore = byScore.reversed();
        }
        return candidates.stream().filter(c -> passes(direction, c.shortScore(), threshold))
                .sorted(byScore.thenComparing(Ranked::code)).limit(limit).toList();
    }

    public static boolean passes(Direction direction, BigDecimal shortScore, BigDecimal threshold) {
        return direction.isLong() ? shortScore.compareTo(threshold) > 0 : shortScore.compareTo(threshold.negate()) < 0;
    }
}
