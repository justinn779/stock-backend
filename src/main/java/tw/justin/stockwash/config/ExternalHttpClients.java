package tw.justin.stockwash.config;

import java.net.CookieManager;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 所有外部資料源（TWSE、Yahoo Finance、OECD、US Treasury、SEC EDGAR）共用的逾時設定。
 * 曾經發生過某個來源連線被對方伺服器 tarpit（連線建立但不回應）導致整個請求卡住不回應，
 * 沒有逾時設定的話會一路等到平台層級砍斷，拖垮其他功能，所以一律要求明確的連線/讀取逾時。
 */
public final class ExternalHttpClients {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(15);
    /** 即時報價每一次請求的上限。 */
    public static final Duration QUOTE_TIMEOUT = Duration.ofSeconds(8);

    private ExternalHttpClients() {
    }

    public static RestClient.Builder timeoutBuilder() {
        return builder(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build(), READ_TIMEOUT);
    }

    /** 指定連線與讀取逾時，給需要比預設更短的呼叫（例如自我喚醒）。 */
    public static RestClient.Builder timeoutBuilder(Duration connectTimeout, Duration readTimeout) {
        return builder(HttpClient.newBuilder().connectTimeout(connectTimeout).build(), readTimeout);
    }

    /** 即時報價用：晚到的報價沒有用，所以比其他來源更早放棄。 */
    public static RestClient.Builder quoteBuilder() {
        return builder(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(QUOTE_TIMEOUT)
                .build(), QUOTE_TIMEOUT)
                .defaultHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                        + " (KHTML, like Gecko) Chrome/120.0 Safari/537.36");
    }

    /** 證交所要先取得首頁 cookie 才會回覆真正的資料，所以需要保留 cookie 的版本。 */
    public static RestClient.Builder cookieBuilder(CookieManager cookies) {
        return cookieBuilder(cookies, CONNECT_TIMEOUT, READ_TIMEOUT);
    }

    /**
     * 給沒有人在等的背景工作用。正式環境在美國東岸，回應要跨洲傳輸，15 秒可能收不完。
     *
     * @param readTimeout 從送出請求到收完整個回應的上限，對方一直慢慢送也會在這時停止
     */
    public static RestClient.Builder cookieBuilder(CookieManager cookies, Duration connectTimeout,
            Duration readTimeout) {
        return builder(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(cookies)
                .connectTimeout(connectTimeout)
                .build(), readTimeout);
    }

    private static RestClient.Builder builder(HttpClient httpClient, Duration readTimeout) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(requestFactory);
    }
}
