package tw.justin.stockwash.schedule;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;

/**
 * 每 10 分鐘從公開網址呼叫自己的喚醒端點，讓 Render 免費方案不休眠。
 * 一定要走公開網址：Render 只把從外部進來的請求算成有人使用，呼叫 localhost 擋不住休眠。
 * 網址空白就不呼叫（本機、QA 預設），失敗只寫一行警告。
 *
 * <p>Spring 排程只有一個執行緒，條件檢查、Telegram 輪詢都在上面，所以這裡只把呼叫交給獨立的執行緒就返回；
 * 上一次還沒結束就跳過這一次。
 */
@Service
public class KeepAliveService {

    private static final Logger log = LoggerFactory.getLogger(KeepAliveService.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    static final String PATH = "/api/health/wake";

    private final boolean enabled;
    private final String url;
    private final RestClient http = ExternalHttpClients.timeoutBuilder(TIMEOUT, TIMEOUT).build();
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "keep-alive");
        thread.setDaemon(true);
        return thread;
    });

    public KeepAliveService(@Value("${stockwash.keepalive.enabled:true}") boolean enabled,
            @Value("${stockwash.keepalive.url:${RENDER_EXTERNAL_URL:}}") String url) {
        this.enabled = enabled;
        this.url = url == null ? "" : url.trim().replaceAll("/+$", "");
        if (isActive()) {
            log.info("自我喚醒已啟用：定期呼叫公開網址的 {}", PATH);
        }
    }

    public boolean isActive() {
        return enabled && !url.isEmpty();
    }

    @Scheduled(fixedRateString = "${stockwash.keepalive.interval:PT10M}",
            initialDelayString = "${stockwash.keepalive.interval:PT10M}")
    public void keepAliveJob() {
        ping();
    }

    /** @return 是否交給了呼叫執行緒（上一次還沒結束或沒有設定網址時是 false） */
    public boolean ping() {
        if (!isActive() || !running.compareAndSet(false, true)) {
            return false;
        }
        worker.execute(() -> {
            try {
                http.get().uri(url + PATH).retrieve().toBodilessEntity();
                log.debug("自我喚醒成功");
            } catch (RuntimeException e) {
                log.warn("自我喚醒失敗：{}", e.getClass().getSimpleName());
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
