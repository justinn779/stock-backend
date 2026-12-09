package tw.justin.stockwash.backtest;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BacktestTrade(
        LocalDate entryDate,
        BigDecimal entryPrice,
        LocalDate exitDate,
        BigDecimal exitPrice,
        BigDecimal returnPct) {
}
