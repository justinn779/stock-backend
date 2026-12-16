package tw.justin.stockwash.scoring;

import java.math.BigDecimal;

/**
 * 選股策略可以調整的參數，只影響短期分數和進榜門檻。基本面 0.05、總經 0.15 固定，
 * 籌碼權重是 0.80 − 技術權重，四個面向的合計永遠是 1。
 *
 * 三個技術面權重是相對值，全部相同時等於簡單平均。
 */
public record StrategyParams(int rsiWeight, int macdWeight, int ma5Weight, BigDecimal technicalWeight,
        BigDecimal entryThreshold) {

    private static final BigDecimal TECHNICAL_PLUS_CHIP = new BigDecimal("0.8");

    /** 003 上線時的規則。 */
    public static final StrategyParams V1 = new StrategyParams(2, 2, 2, new BigDecimal("0.5"), new BigDecimal("0.3"));

    /** 去掉多餘的 0，相同的值才會相等（資料庫讀出來是 0.50）。 */
    public StrategyParams {
        technicalWeight = technicalWeight.stripTrailingZeros();
        entryThreshold = entryThreshold.stripTrailingZeros();
    }

    public BigDecimal chipWeight() {
        return TECHNICAL_PLUS_CHIP.subtract(technicalWeight).stripTrailingZeros();
    }

    public boolean equalTechnicalWeights() {
        return rsiWeight == macdWeight && macdWeight == ma5Weight;
    }
}
