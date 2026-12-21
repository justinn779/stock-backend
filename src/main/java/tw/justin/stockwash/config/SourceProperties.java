package tw.justin.stockwash.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 外部來源的網址、請求間隔與重試，預設值在 application.yml。
 *
 * @param patientConnectTimeout 每日篩選與每週調整的連線逾時
 * @param patientReadTimeout    同上，從送出請求到收完回應的上限
 * @param retryDelays      每日篩選每次失敗後等多久再試，總次數是這裡的個數 + 1
 * @param shortRetryDelays 網頁按鈕和盤後排程用的重試，有人在等，所以不能太久
 */
@ConfigurationProperties(prefix = "stockwash.sources")
public record SourceProperties(String twseBaseUrl, String twseOpenapiBaseUrl, String tpexBaseUrl, String yahooBaseUrl,
        String macroDatasetUrl, String telegramBaseUrl, Duration requestInterval,
        Duration patientConnectTimeout, Duration patientReadTimeout,
        List<Duration> retryDelays, List<Duration> shortRetryDelays) {
}
