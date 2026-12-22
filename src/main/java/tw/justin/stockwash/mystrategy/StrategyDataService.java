package tw.justin.stockwash.mystrategy;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.job.ExclusiveJob;
import tw.justin.stockwash.job.JobLockStore;

/**
 * 007 試算用的每日資料（BE1、BE2；之後 BE3 的快照也放在這裡）。
 * 每日選股發布清單、放掉鎖之後才開始，使用自己的鎖；失敗只記錄，不影響清單。
 * 每日選股或每週調整要執行時停止，下次從已存好的進度接續。
 */
@Service
public class StrategyDataService {

    private static final Logger log = LoggerFactory.getLogger(StrategyDataService.class);
    private static final Duration STALE_AFTER = Duration.ofMinutes(10);
    /** 等每日選股放掉鎖最多多久。 */
    private static final Duration WAIT_FOR_SCREENER = Duration.ofMinutes(2);

    private final CorporateEventSync events;
    private final TotalReturnIndexSync index;
    private final JobLockStore locks;
    private final boolean enabled;
    private final ExclusiveJob exclusive;
    private final ExecutorService starter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "strategy-data-starter");
        t.setDaemon(true);
        return t;
    });

    public StrategyDataService(CorporateEventSync events, TotalReturnIndexSync index, JobLockStore locks,
            @Value("${stockwash.my-strategy.data-sync-enabled:true}") boolean enabled) {
        this.events = events;
        this.index = index;
        this.locks = locks;
        this.enabled = enabled;
        this.exclusive = new ExclusiveJob("strategy-data", JobLockStore.SNAPSHOT, locks, STALE_AFTER);
    }

    /** 每日選股發布清單後呼叫，立刻返回。 */
    public void afterScreenerPublished(LocalDate dataDate) {
        if (!enabled) {
            return;
        }
        starter.execute(() -> {
            if (!waitForScreenerUnlock()) {
                log.warn("每日選股一直沒有放掉鎖，這次不更新試算資料（資料日 {}）", dataDate);
                return;
            }
            start(dataDate);
        });
    }

    /** @return false 代表已有人在更新 */
    public boolean start(LocalDate dataDate) {
        return exclusive.start(session -> {
            session.launch(0, () -> run(dataDate));
            return true;
        }, running -> Optional.of(false));
    }

    /** 每日選股或每週調整要開始時，正在跑的更新在下一個檢查點停止。 */
    private boolean preempted() {
        return exclusive.stopping() || locks.isHeld(JobLockStore.SCREENER, STALE_AFTER)
                || locks.isHeld(JobLockStore.TUNING, STALE_AFTER);
    }

    private void run(LocalDate dataDate) {
        BooleanSupplier cancelled = this::preempted;
        try {
            int eventCount = events.syncThrough(dataDate, cancelled);
            int indexDays = index.syncThrough(dataDate, cancelled);
            log.info("試算資料更新完成：資料日 {}，公司事件 {} 筆，報酬指數 {} 天", dataDate, eventCount, indexDays);
        } catch (RuntimeException e) {
            if (ExclusiveJob.isLockLost(e)) {
                throw e;
            }
            log.warn("試算資料更新失敗（資料日 {}），試算維持使用前一個資料日：{}", dataDate, e.toString());
        }
    }

    private boolean waitForScreenerUnlock() {
        long until = System.nanoTime() + WAIT_FOR_SCREENER.toNanos();
        while (locks.isHeld(JobLockStore.SCREENER, STALE_AFTER)) {
            if (System.nanoTime() > until) {
                return false;
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    @PreDestroy
    void shutdown() {
        starter.shutdownNow();
        exclusive.shutdown();
    }
}
