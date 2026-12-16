package tw.justin.stockwash.screener;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 每日篩選的設定，預設值在 application.yml。 */
@ConfigurationProperties(prefix = "stockwash.screener")
public record ScreenerProperties(String triggerToken, int backfillDays, int marginBackfillDays, int retentionDays,
        Duration staleAfter) {
}
