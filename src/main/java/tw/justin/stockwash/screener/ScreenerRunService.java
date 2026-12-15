package tw.justin.stockwash.screener;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.MarketHttpClient;
import tw.justin.stockwash.market.TwDates;

/** 觸發每日篩選：決定資料日、確保同時只有一個工作，並在背景執行。 */
@Service
public class ScreenerRunService {

    private static final Logger log = LoggerFactory.getLogger(ScreenerRunService.class);
    private static final int HEARTBEAT_SECONDS = 30;
    private static final int LOCK_ATTEMPTS = 50;
    /** 這些狀態代表那個資料日不會再有新的清單。 */
    private static final Set<ScreenerRunStore.Status> SETTLED = EnumSet.of(ScreenerRunStore.Status.COMPLETED,
            ScreenerRunStore.Status.NON_TRADING_DAY, ScreenerRunStore.Status.EXPIRED);

    /** @param active true 代表工作正在執行（剛開始，或原本就在跑） */
    public record Trigger(ScreenerRunStore.Run run, boolean active) {
    }

    /** 鎖被別人接手，或服務正在關閉。 */
    private static final class LockLostException extends RuntimeException {
        LockLostException() {
            super("已失去執行權");
        }
    }

    private final ScreenerJob job;
    private final ScreenerRunStore runStore;
    private final ScreenerStore store;
    private final ScreenerProperties properties;
    private final MarketHttpClient marketHttp;
    private final Clock clock;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> daemon(r, "screener"));
    private final ScheduledExecutorService heartbeats = Executors
            .newSingleThreadScheduledExecutor(r -> daemon(r, "screener-heartbeat"));
    private volatile String currentOwner;
    private volatile boolean stopping;

    public ScreenerRunService(ScreenerJob job, ScreenerRunStore runStore, ScreenerStore store,
            ScreenerProperties properties, MarketHttpClient marketHttp, Clock clock) {
        this.job = job;
        this.runStore = runStore;
        this.store = store;
        this.properties = properties;
        this.marketHttp = marketHttp;
        this.clock = clock;
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    public Trigger trigger() {
        String owner = UUID.randomUUID().toString();
        for (int i = 0; !runStore.tryLock(owner, properties.staleAfter()); i++) {
            Optional<ScreenerRunStore.Run> latest = runStore.latest();
            if (latest.isPresent() && latest.get().status() == ScreenerRunStore.Status.RUNNING) {
                return new Trigger(latest.get(), true);
            }
            if (i == LOCK_ATTEMPTS) {
                throw new IllegalStateException("有其他工作持有鎖，但找不到執行紀錄");
            }
            pause(); // 另一個觸發剛拿到鎖、還沒建立紀錄，或剛結束還沒放掉鎖
        }
        try {
            runStore.closeInterrupted(Instant.now(clock));
            store.abandonInterruptedNotifications();
            LocalDate dataDate = TwDates.dataDate(clock);
            Optional<ScreenerRunStore.Run> last = runStore.latest(dataDate);
            boolean settled = last.isPresent()
                    && (SETTLED.contains(last.get().status()) || store.day(dataDate).isPresent());
            if (settled && !job.hasFollowUp(dataDate)) {
                runStore.unlock(owner);
                return new Trigger(last.get(), false);
            }
            ScreenerRunStore.Run run = runStore.create(dataDate, Instant.now(clock));
            worker.execute(() -> execute(run, owner));
            return new Trigger(run, true);
        } catch (RuntimeException e) {
            runStore.unlock(owner);
            throw e;
        }
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void execute(ScreenerRunStore.Run run, String owner) {
        currentOwner = owner;
        log.info("每日篩選開始：資料日 {}（執行編號 {}）", run.dataDate(), run.id());
        ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(() -> beat(owner), HEARTBEAT_SECONDS,
                HEARTBEAT_SECONDS, TimeUnit.SECONDS);
        ScreenerJob.Progress progress = new ScreenerJob.Progress() {
            @Override
            public void step(String step) {
                runStore.step(run.id(), step);
            }

            @Override
            public void alive() {
                if (!runStore.heartbeat(owner)) {
                    throw new LockLostException();
                }
            }
        };
        try {
            ScreenerJob.Result result = marketHttp
                    .patiently(() -> job.run(run.id(), run.dataDate(), progress));
            runStore.finish(run.id(), result.status(), result.failedSource(), result.detail(), Instant.now(clock));
            if (result.failedSource() == null) {
                log.info("每日篩選結束：{} {}", run.dataDate(), result.status());
            } else {
                log.warn("每日篩選沒有發布清單：{} {}，來源 {}，原因：{}", run.dataDate(), result.status(),
                        result.failedSource(), result.detail());
            }
        } catch (LockLostException e) {
            log.warn("每日篩選停止（執行編號 {}）：{}", run.id(), e.getMessage());
        } catch (Throwable e) { // 包含 OutOfMemoryError，否則紀錄會一直停在 RUNNING
            if (stopping) {
                // 保留 RUNNING，排程才會重新觸發並接手；寫成 FAILED 就不會再試
                log.warn("每日篩選因服務關閉而中斷（執行編號 {}）", run.id());
                return;
            }
            log.error("每日篩選失敗（執行編號 {}）", run.id(), e);
            runStore.finish(run.id(), ScreenerRunStore.Status.FAILED, null, e.toString(), Instant.now(clock));
        } finally {
            heartbeat.cancel(false);
            runStore.unlock(owner);
            currentOwner = null;
        }
    }

    private void beat(String owner) {
        try {
            runStore.heartbeat(owner);
        } catch (RuntimeException e) {
            log.warn("心跳更新失敗：{}", e.getMessage()); // 丟出例外會讓之後的心跳都停止
        }
    }

    /** 正常關閉時立刻放掉鎖，下一個實例不必等 10 分鐘。 */
    @PreDestroy
    void shutdown() {
        stopping = true;
        String owner = currentOwner;
        if (owner != null) {
            log.warn("服務關閉，每日篩選中斷，下次觸發會從已存好的進度繼續");
            runStore.unlock(owner);
        }
        heartbeats.shutdownNow();
        worker.shutdownNow();
    }
}
