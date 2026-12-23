package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;

/**
 * 已檢查過的試算參數（api.md 的 {@code StrategyInput} 加上投入金額）。檢查與正規化在 {@code TrialInput}。
 *
 * @param directions      LONG、SHORT 或兩者（偏多在前）
 * @param takeProfit      null 是關閉
 * @param stopLoss        null 是關閉
 * @param amountPerStock  只有 FIXED 有值
 */
public record TrialSpec(long principal, StrategyParams score, List<Direction> directions, Logic logic,
        List<Condition> conditions, ExitRule takeProfit, ExitRule stopLoss, int maxHoldingDays, boolean scoreWeakens,
        boolean conditionsFail, Allocation allocation, Long amountPerStock, int maxPositions, int picksPerDirection,
        boolean skipLimitLocked) {

    public enum Logic {
        AND, OR
    }

    public enum Operator {
        GT, GTE, LT, LTE;

        boolean test(double value, double threshold) {
            if (Double.isNaN(value)) {
                return false;
            }
            int c = Double.compare(value, threshold);
            return switch (this) {
                case GT -> c > 0;
                case GTE -> c >= 0;
                case LT -> c < 0;
                case LTE -> c <= 0;
            };
        }
    }

    public enum Allocation {
        EQUAL, SCORE_WEIGHTED, FIXED
    }

    public enum ExitMode {
        PCT, ATR
    }

    public record Condition(ConditionKey key, Operator operator, BigDecimal value) {
    }

    public record ExitRule(ExitMode mode, BigDecimal value) {

        private static final BigDecimal V1_MULTIPLE = new BigDecimal("0.5");

        /** 停利或停損的幅度（%）。ATR 是 expectedMovePct × 倍數 ÷ 0.5，v1 的 0.5 倍剛好等於 expectedMovePct。 */
        public BigDecimal movePct(BigDecimal expectedMovePct) {
            return mode == ExitMode.PCT ? value
                    : expectedMovePct.multiply(value).divide(V1_MULTIPLE, 12, RoundingMode.HALF_UP);
        }
    }

    public boolean hasConditions() {
        return !conditions.isEmpty();
    }
}
