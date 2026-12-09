package tw.justin.stockwash.backtest;

import java.math.BigDecimal;
import java.util.List;

public record BacktestResultDto(
        String code,
        String strategyName,
        int barCount,
        BigDecimal totalReturnPct,
        BigDecimal buyHoldReturnPct,
        BigDecimal winRatePct,
        BigDecimal maxDrawdownPct,
        int tradeCount,
        List<BacktestTrade> trades) {
}
