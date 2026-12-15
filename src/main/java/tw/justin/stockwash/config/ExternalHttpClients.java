package tw.justin.stockwash.config;

import java.net.CookieManager;
import java.net.CookiePolicy;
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

    private ExternalHttpClients() {
    }

    public static RestClient.Builder timeoutBuilder() {
        return builder(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
    }

    /** 證交所要先取得首頁 cookie 才會回覆真正的資料，所以需要保留 cookie 的版本。 */
    public static RestClient.Builder cookieBuilder() {
        return builder(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(CONNECT_TIMEOUT)
                .build());
    }

    private static RestClient.Builder builder(HttpClient httpClient) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder().requestFactory(requestFactory);
    }
}
