package tw.justin.stockwash.market;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.SourceProperties;

/** 證交所與櫃買中心共用的 HTTP 出口：同一個網站依序送出、保持間隔，失敗時重試。 */
@Component
public class MarketHttpClient {

    private static final Logger log = LoggerFactory.getLogger(MarketHttpClient.class);
    private static final int ATTEMPTS = 3;

    private final RestClient restClient;
    private final SourceProperties sources;
    private final Map<String, Long> lastRequestAt = new HashMap<>();
    private boolean twseCookieReady;

    public MarketHttpClient(SourceProperties sources) {
        this.sources = sources;
        this.restClient = ExternalHttpClients.cookieBuilder()
                .defaultHeader("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36")
                .build();
    }

    public byte[] twse(MarketSource source, String path) {
        return get(source, sources.twseBaseUrl(), path, true);
    }

    public byte[] twseOpenapi(MarketSource source, String path) {
        return get(source, sources.twseOpenapiBaseUrl(), path, false);
    }

    public byte[] tpex(MarketSource source, String path) {
        return get(source, sources.tpexBaseUrl(), path, false);
    }

    private synchronized byte[] get(MarketSource source, String baseUrl, String path, boolean needsCookie) {
        String reason = "";
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                if (needsCookie && !twseCookieReady) {
                    // 沒有首頁的 cookie 會被當成機器人，回覆假的「查無資料」
                    request(baseUrl, "/zh/");
                    twseCookieReady = true;
                }
                byte[] body = request(baseUrl, path);
                if (body != null && body.length > 0) {
                    return body;
                }
                reason = "回應是空的";
            } catch (RestClientException e) {
                reason = e.getMessage();
                twseCookieReady = twseCookieReady && !needsCookie;
            }
            log.warn("{} 第 {} 次請求失敗：{}", source, attempt, reason);
        }
        throw new SourceException(source, SourceException.Kind.FAILED, reason);
    }

    private byte[] request(String baseUrl, String path) {
        waitForTurn(baseUrl);
        try {
            return restClient.get().uri(URI.create(baseUrl + path)).retrieve().body(byte[].class);
        } finally {
            lastRequestAt.put(baseUrl, System.nanoTime());
        }
    }

    private void waitForTurn(String baseUrl) {
        Long last = lastRequestAt.get(baseUrl);
        if (last == null) {
            return;
        }
        long waitMillis = sources.requestInterval().toMillis() - (System.nanoTime() - last) / 1_000_000;
        if (waitMillis <= 0) {
            return;
        }
        try {
            Thread.sleep(waitMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待請求間隔時被中斷", e);
        }
    }
}
