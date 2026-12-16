package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/** 一個版本在一段期間的回測數字。比率都是 %，保留 16 位小數，對外才四捨五入。 */
record BacktestStats(LocalDate from, LocalDate to, LocalDate lastOutcomeDate, int signalDays, int success, int failed,
        int missed, int excluded, BigDecimal avgNetReturnPct, BigDecimal maxDrawdownPct,
        BigDecimal controlSuccessRate, BigDecimal controlAvgNetReturnPct, int controlSample) {

    int trades() {
        return success + failed + missed;
    }

    BigDecimal successRate() {
        return trades() == 0 ? null
                : BigDecimal.valueOf(success * 100L).divide(BigDecimal.valueOf(trades()), Trade.SCALE,
                        RoundingMode.HALF_UP);
    }
}
