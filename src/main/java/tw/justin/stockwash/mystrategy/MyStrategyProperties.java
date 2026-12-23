package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 試算的設定。正式環境一律用預設值，較小的數字只給 QA（back.md BE9）。 */
@Component
public class MyStrategyProperties {

    private final int trialDays;
    private final BigDecimal costPct;
    private final int limitPerMinute;
    private final int limitPerHour;
    private final int globalLimitPerHour;

    public MyStrategyProperties(@Value("${stockwash.my-strategy.trial-days:250}") int trialDays,
            @Value("${stockwash.my-strategy.cost-pct:0.585}") BigDecimal costPct,
            @Value("${stockwash.my-strategy.limit-per-minute:10}") int limitPerMinute,
            @Value("${stockwash.my-strategy.limit-per-hour:60}") int limitPerHour,
            @Value("${stockwash.my-strategy.global-limit-per-hour:200}") int globalLimitPerHour) {
        this.trialDays = trialDays;
        this.costPct = costPct.stripTrailingZeros();
        this.limitPerMinute = limitPerMinute;
        this.limitPerHour = limitPerHour;
        this.globalLimitPerHour = globalLimitPerHour;
    }

    /** 選股日數，快照要多一天（資料日）。 */
    public int trialDays() {
        return trialDays;
    }

    public BigDecimal costPct() {
        return costPct;
    }

    public int limitPerMinute() {
        return limitPerMinute;
    }

    public int limitPerHour() {
        return limitPerHour;
    }

    public int globalLimitPerHour() {
        return globalLimitPerHour;
    }
}
