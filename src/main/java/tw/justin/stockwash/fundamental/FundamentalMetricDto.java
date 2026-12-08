package tw.justin.stockwash.fundamental;

import java.math.BigDecimal;
import java.time.LocalDate;
import tw.justin.stockwash.persistence.FundamentalMetric;

public record FundamentalMetricDto(String code, LocalDate asOfDate, BigDecimal peRatio, BigDecimal dividendYield,
        BigDecimal pbRatio, String revenueYearMonth, Long monthlyRevenue, BigDecimal revenueMomPct,
        BigDecimal revenueYoyPct) {

    public static FundamentalMetricDto from(FundamentalMetric metric) {
        return new FundamentalMetricDto(metric.getCode(), metric.getAsOfDate(), metric.getPeRatio(),
                metric.getDividendYield(), metric.getPbRatio(), metric.getRevenueYearMonth(),
                metric.getMonthlyRevenue(), metric.getRevenueMomPct(), metric.getRevenueYoyPct());
    }
}
