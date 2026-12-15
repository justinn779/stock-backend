package tw.justin.stockwash.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 外部來源的網址與請求間隔，預設值在 application.yml。 */
@ConfigurationProperties(prefix = "stockwash.sources")
public record SourceProperties(String twseBaseUrl, String twseOpenapiBaseUrl, String tpexBaseUrl, String yahooBaseUrl,
        String macroDatasetUrl, String telegramBaseUrl, Duration requestInterval) {
}
