package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.scoring.DimensionScore;

/** 從通過成交金額與歷史天數條件的股票裡，選出偏多、偏空各最多 5 檔。 */
public final class SignalSelector {

    public static final int MAX_PER_DIRECTION = 5;
    private static final BigDecimal THRESHOLD = new BigDecimal("0.3");

    /**
     * @param institutionalRatio 三大法人買賣超股數 × 收盤價 ÷ 成交金額
     * @param dimensions         短期的四個面向
     */
    public record Candidate(String code, String name, Exchange exchange, BigDecimal close, BigDecimal shortScore,
            BigDecimal midScore, BigDecimal institutionalRatio, List<DimensionScore> dimensions,
            BigDecimal expectedMovePct) {
    }

    private SignalSelector() {
    }

    /** 不足 5 檔就回傳實際的檔數，不硬湊。 */
    public static List<Candidate> select(Direction direction, List<Candidate> candidates) {
        Comparator<Candidate> byScore = Comparator.comparing(Candidate::shortScore)
                .thenComparing(Candidate::midScore)
                .thenComparing(Candidate::institutionalRatio);
        if (direction.isLong()) {
            byScore = byScore.reversed();
        }
        return candidates.stream()
                .filter(c -> direction.isLong() ? c.shortScore().compareTo(THRESHOLD) > 0
                        : c.shortScore().compareTo(THRESHOLD.negate()) < 0)
                .sorted(byScore.thenComparing(Candidate::code))
                .limit(MAX_PER_DIRECTION)
                .toList();
    }
}
