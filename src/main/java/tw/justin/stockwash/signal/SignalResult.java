package tw.justin.stockwash.signal;

import java.math.BigDecimal;

/**
 * 單一策略對單一標的的判斷結果。score 範圍 -1（看跌）到 +1（看漲），
 * signalType 是給人看的分類（BUY/SELL/HOLD/WARNING/OK/UNKNOWN）。
 */
public record SignalResult(String strategyName, String signalType, BigDecimal score, String rationale) {
}
