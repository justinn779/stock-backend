package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.util.List;

/** 候選在驗證期要同時符合的四個條件。一律用沒有四捨五入的數字比較。 */
final class AdoptionRule {

    enum Code {
        NET_RETURN, BEATS_CONTROL, DRAWDOWN, MIN_TRADES
    }

    /** candidateValue、referenceValue 沒有交易時是 null，這時一律不通過。 */
    record Check(Code code, boolean passed, BigDecimal candidateValue, BigDecimal referenceValue) {
    }

    private AdoptionRule() {
    }

    static List<Check> check(BacktestStats candidate, BacktestStats current, int minTrades) {
        BigDecimal successRate = candidate.successRate();
        return List.of(
                new Check(Code.NET_RETURN, greater(candidate.avgNetReturnPct(), current.avgNetReturnPct()),
                        candidate.avgNetReturnPct(), current.avgNetReturnPct()),
                new Check(Code.BEATS_CONTROL, greater(successRate, candidate.controlSuccessRate()), successRate,
                        candidate.controlSuccessRate()),
                new Check(Code.DRAWDOWN, candidate.maxDrawdownPct().compareTo(current.maxDrawdownPct()) <= 0,
                        candidate.maxDrawdownPct(), current.maxDrawdownPct()),
                new Check(Code.MIN_TRADES, candidate.trades() >= minTrades, BigDecimal.valueOf(candidate.trades()),
                        BigDecimal.valueOf(minTrades)));
    }

    static boolean greater(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) > 0;
    }
}
