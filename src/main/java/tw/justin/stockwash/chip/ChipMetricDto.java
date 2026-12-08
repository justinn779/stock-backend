package tw.justin.stockwash.chip;

import java.time.LocalDate;
import tw.justin.stockwash.persistence.ChipMetric;

public record ChipMetricDto(String code, LocalDate tradeDate, Long foreignNetShares, Long trustNetShares,
        Long dealerNetShares, Long institutionalNetShares, Long marginBalance, Long marginBalanceChange,
        Long shortBalance, Long shortBalanceChange) {

    public static ChipMetricDto from(ChipMetric metric) {
        return new ChipMetricDto(metric.getCode(), metric.getTradeDate(), metric.getForeignNetShares(),
                metric.getTrustNetShares(), metric.getDealerNetShares(), metric.getInstitutionalNetShares(),
                metric.getMarginBalance(), metric.getMarginBalanceChange(), metric.getShortBalance(),
                metric.getShortBalanceChange());
    }
}
