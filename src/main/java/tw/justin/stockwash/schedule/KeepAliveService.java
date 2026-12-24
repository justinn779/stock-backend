package tw.justin.stockwash.schedule;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;

/**
 * 每 10 分鐘從公開網址呼叫自己的喚醒端點，讓 Render 免費方案不休眠。
 * 一定要走公開網址：Render 只把從外部進來的請求算成有人使用，呼叫 localhost 擋不住休眠。
 * 網址空白就不呼叫（本機、QA 預設），失敗只寫一行警告。
 *
 * <p>計時用自己的執行緒，不用 Spring 的 {@code @Scheduled}：Spring 排程只有一個執行緒，美股日資料這類同步工作
 * 一跑就是十幾分鐘，喚醒排在它後面就叫不出去，Render 15 分鐘沒有外部請求就停掉服務（2026-12-24 06:30 停機）。
 * 呼叫本身交給另一個執行緒，上一次還沒結束就跳過這一次。
 */
@Service
public class KeepAliveService {

    private static final Logger log = LoggerFactory.getLogger(KeepAliveService.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    static final String PATH = "/api/health/wake";

    private final boolean enabled;
    private final String url;
    private final Duration interval;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "keep-alive-timer");
        thread.setDaemon(true);
        return thread;
    });
    private final RestClient http = ExternalHttpClients.timeoutBuilder(TIMEOUT, TIMEOUT).build();
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "keep-alive");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public KeepAliveService(@Value("${stockwash.keepalive.enabled:true}") boolean enabled,
            @Value("${stockwash.keepalive.url:${RENDER_EXTERNAL_URL:}}") String url,
            @Value("${stockwash.keepalive.interval:PT10M}") Duration interval) {
        this.enabled = enabled;
        this.url = url == null ? "" : url.trim().replaceAll("/+$", "");
        this.interval = interval;
    }

    KeepAliveService(boolean enabled, String url) {
        this(enabled, url, Duration.ofMinutes(10));
    }

    /** 啟用時開始計時：第一次在一個間隔之後，之後每個間隔一次。 */
    @PostConstruct
    void start() {
        if (!isActive()) {
            return;
        }
        long nanos = interval.toNanos();
        timer.scheduleAtFixedRate(this::pingSafely, nanos, nanos, TimeUnit.NANOSECONDS);
        log.info("自我喚醒已啟用：每隔 {} 呼叫公開網址的 {}", interval, PATH);
    }

    /** 例外不能往外丟，否則 ScheduledExecutorService 會停掉之後所有的呼叫。 */
    private void pingSafely() {
        try {
            ping();
        } catch (RuntimeException e) {
            log.warn("自我喚醒排程失敗：{}", e.toString());
        }
    }

    public boolean isActive() {
        return enabled && !url.isEmpty();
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
        timer.shutdownNow();
        worker.shutdownNow();
    }
}
