package tw.justin.stockwash.usfundamental;

import java.math.BigDecimal;
import java.time.LocalDate;
import tw.justin.stockwash.persistence.UsFundamentalMetric;

public record UsFundamentalMetricDto(
        String code,
        LocalDate asOfDate,
        BigDecimal peRatio,
        BigDecimal epsTtm,
        String revenuePeriod,
        Long quarterlyRevenue,
        BigDecimal revenueQoqPct,
        BigDecimal revenueYoyPct) {

    public static UsFundamentalMetricDto from(UsFundamentalMetric entity) {
        return new UsFundamentalMetricDto(entity.getCode(), entity.getAsOfDate(), entity.getPeRatio(),
                entity.getEpsTtm(), entity.getRevenuePeriod(), entity.getQuarterlyRevenue(),
                entity.getRevenueQoqPct(), entity.getRevenueYoyPct());
    }
}
