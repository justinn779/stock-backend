package tw.justin.stockwash.config;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 所有外部資料源（TWSE、Yahoo Finance、FRED、SEC EDGAR）共用的逾時設定。
 * 曾經發生過某個來源（FRED）連線被對方伺服器 tarpit（連線建立但不回應）導致整個請求卡住不回應，
 * 沒有逾時設定的話會一路等到平台層級砍斷，拖垮其他功能，所以一律要求明確的連線/讀取逾時。
 */
public final class ExternalHttpClients {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(15);

    private ExternalHttpClients() {
    }

    public static RestClient.Builder timeoutBuilder() {
        return builder(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT));
    }

    /** FRED 的伺服器對 Java HttpClient 預設協商的 HTTP/2 連線常丟 RST_STREAM，強制走 HTTP/1.1 才穩定。 */
    public static RestClient.Builder http1TimeoutBuilder() {
        return builder(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_TIMEOUT));
    }

    private static RestClient.Builder builder(HttpClient.Builder httpClientBuilder) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClientBuilder.build());
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder().requestFactory(requestFactory);
    }
}
