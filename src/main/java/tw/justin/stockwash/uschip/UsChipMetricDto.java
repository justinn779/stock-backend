package tw.justin.stockwash.uschip;

import java.time.LocalDate;
import tw.justin.stockwash.persistence.UsChipMetric;

public record UsChipMetricDto(
        String code,
        LocalDate asOfDate,
        Integer windowDays,
        Long insiderBuyShares,
        Long insiderSellShares,
        Long insiderNetShares,
        Integer insiderBuyCount,
        Integer insiderSellCount) {

    public static UsChipMetricDto from(UsChipMetric entity) {
        return new UsChipMetricDto(entity.getCode(), entity.getAsOfDate(), entity.getWindowDays(),
                entity.getInsiderBuyShares(), entity.getInsiderSellShares(), entity.getInsiderNetShares(),
                entity.getInsiderBuyCount(), entity.getInsiderSellCount());
    }
}
