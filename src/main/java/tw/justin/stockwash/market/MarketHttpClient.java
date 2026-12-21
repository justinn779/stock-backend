package tw.justin.stockwash.market;

import jakarta.annotation.PreDestroy;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.SourceProperties;

/** 證交所與櫃買中心共用的 HTTP 出口：同一個網站依序送出、保持間隔，失敗時重試。 */
@Component
public class MarketHttpClient {

    private static final Logger log = LoggerFactory.getLogger(MarketHttpClient.class);

    private final RestClient webClient;
    private final RestClient patientClient;
    private final SourceProperties sources;
    private final Map<String, Long> lastRequestAt = new HashMap<>();
    private final MarketLock lock;
    /** 有值代表使用較長的逾時和重試；回傳 true 時放棄等待。 */
    private final ThreadLocal<BooleanSupplier> patient = new ThreadLocal<>();
    private boolean twseCookieReady;
    private volatile boolean stopping;

    @Autowired
    public MarketHttpClient(SourceProperties sources, MarketLock lock) {
        this(sources, lock, new CookieManager(null, CookiePolicy.ACCEPT_ALL));
    }

    /** 兩種逾時共用 cookie，不然換用另一種時會被證交所當成機器人。 */
    private MarketHttpClient(SourceProperties sources, MarketLock lock, CookieManager cookies) {
        this(sources, lock, ExternalHttpClients.cookieBuilder(cookies), ExternalHttpClients.cookieBuilder(cookies,
                sources.patientConnectTimeout(), sources.patientReadTimeout()));
    }

    MarketHttpClient(SourceProperties sources, MarketLock lock, RestClient.Builder web, RestClient.Builder patient) {
        this.sources = sources;
        this.lock = lock;
        this.webClient = build(web);
        this.patientClient = build(patient);
    }

    private static RestClient build(RestClient.Builder builder) {
        return builder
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

    /** 在這個範圍內的請求改用較長的逾時和重試。只給背景工作用，沒有人在等它回應。 */
    public <T> T patiently(Supplier<T> work) {
        return patiently(work, () -> false);
    }

    /** @param cancelled 等待重試時每秒檢查一次，true 就丟出 {@link CancellationException}，不必等到重試結束 */
    public <T> T patiently(Supplier<T> work, BooleanSupplier cancelled) {
        patient.set(cancelled);
        try {
            return work.get();
        } finally {
            patient.remove();
        }
    }

    private byte[] get(MarketSource source, String baseUrl, String path, boolean needsCookie) {
        return lock.call(() -> getLocked(source, baseUrl, path, needsCookie));
    }

    private byte[] getLocked(MarketSource source, String baseUrl, String path, boolean needsCookie) {
        BooleanSupplier cancelled = patient.get();
        List<Duration> delays = cancelled != null ? sources.retryDelays() : sources.shortRetryDelays();
        for (int attempt = 1;; attempt++) {
            String reason;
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
            } catch (RuntimeException e) {
                // 不能只攔 RestClientException：讀取途中逾時，關閉壓縮串流時會丟出 NullPointerException
                if (interrupted(e)) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("請求 " + source + " 時被中斷", e);
                }
                reason = e.toString();
                twseCookieReady = twseCookieReady && !needsCookie;
            }
            if (attempt > delays.size()) {
                log.warn("{} 第 {} 次請求失敗，不再重試：{}", source, attempt, reason);
                throw new SourceException(source, SourceException.Kind.FAILED, reason);
            }
            Duration delay = delays.get(attempt - 1);
            log.warn("{} 第 {} 次請求失敗，{} 秒後重試：{}", source, attempt, delay.toSeconds(), reason);
            waitForRetry(delay, cancelled);
        }
    }

    private static void waitForRetry(Duration delay, BooleanSupplier cancelled) {
        long until = System.nanoTime() + delay.toNanos();
        for (long left = delay.toMillis(); left > 0; left = (until - System.nanoTime()) / 1_000_000) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new CancellationException("等待重試時被要求停止");
            }
            sleep(Math.min(left, 1000));
        }
    }

    /** JDK 在讀取回應內容時會吞掉中斷訊號，所以服務關閉時要另外記下來，才不會繼續重試。 */
    @PreDestroy
    void stop() {
        stopping = true;
    }

    /** 服務關閉時執行緒會被中斷，這不是來源的問題。 */
    private boolean interrupted(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedException) {
                return true;
            }
        }
        return stopping || Thread.currentThread().isInterrupted();
    }

    private byte[] request(String baseUrl, String path) {
        waitForTurn(baseUrl);
        try {
            RestClient client = patient.get() == null ? webClient : patientClient;
            return client.get().uri(URI.create(baseUrl + path)).retrieve().body(byte[].class);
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
        sleep(waitMillis);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待下一次請求時被中斷", e);
        }
    }
}
