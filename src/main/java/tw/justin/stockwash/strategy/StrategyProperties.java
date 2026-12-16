package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 回測與每週調整的設定，預設值在 application.yml。只有 QA 會改用較小的數字。
 *
 * @param adminToken          退回版本與開關自動更換的憑證
 * @param backtestDays        選股日總數
 * @param validationDays      其中最後幾天是驗證期
 * @param minTuningTrades     候選在調整期至少要有幾筆
 * @param minValidationTrades 候選在驗證期至少要有幾筆
 * @param rollbackMinResults  累計幾筆實際結果後才檢查要不要自動退回
 * @param costPct             來回成本（%）
 */
@ConfigurationProperties(prefix = "stockwash.strategy")
public record StrategyProperties(String adminToken, int backtestDays, int validationDays, int minTuningTrades,
        int minValidationTrades, int rollbackMinResults, BigDecimal costPct) {

    public StrategyProperties {
        if (validationDays < 1 || backtestDays < validationDays + 2) {
            throw new IllegalArgumentException("選股日總數至少要比驗證期多 2 日，調整期才有資料");
        }
    }

    public TuningSettings tuningSettings() {
        return new TuningSettings(backtestDays, validationDays, minTuningTrades, minValidationTrades, costPct);
    }
}
