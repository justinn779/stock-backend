package tw.justin.stockwash.mystrategy;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.api.ApiException;
import tw.justin.stockwash.job.ExclusiveJob;
import tw.justin.stockwash.job.JobLockStore;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.market.TwDates;

/**
 * 007 試算用的每日資料：公司事件（BE1）、報酬指數（BE2）、快照（BE3）。
 * <ul>
 * <li>每日選股發布清單、放掉鎖之後自動執行；也可以用 {@code POST /api/my-strategy/snapshot-runs} 手動觸發。</li>
 * <li>使用自己的鎖；每日選股或每週調整要執行時停止，下次從已存好的進度接續。失敗只記錄，不影響清單。</li>
 * <li>平日 21:30 以後自動執行時不大量補算，只算最新一天。</li>
 * </ul>
 */
@Service
public class StrategyDataService {

    private static final Logger log = LoggerFactory.getLogger(StrategyDataService.class);
    private static final Duration STALE_AFTER = Duration.ofMinutes(10);
    /** 等每日選股放掉鎖最多多久。 */
    private static final Duration WAIT_FOR_SCREENER = Duration.ofMinutes(2);
    static final LocalTime NO_BULK_AFTER = LocalTime.of(21, 30);

    /** @param active true 代表工作正在執行（剛開始，或原本就在跑） */
    public record Trigger(SnapshotRunStore.Run run, boolean active) {
    }

    private final CorporateEventSync events;
    private final TotalReturnIndexSync index;
    private final SnapshotBuilder snapshots;
    private final SnapshotRunStore runs;
    private final MarketDataStore marketData;
    private final JobLockStore locks;
    private final Clock clock;
    private final boolean enabled;
    private final ExclusiveJob exclusive;
    /**
     * 手動觸發要的是「補齊」。觸發時如果自動的那次（晚上只算最新一天）正在跑，會沿用那一筆，
     * 所以記下來，讓那次算完最新一天後接著補齊（QA 007-1 觀察①）。
     */
    private final AtomicBoolean bulkWanted = new AtomicBoolean();
    private final ExecutorService starter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "strategy-data-starter");
        t.setDaemon(true);
        return t;
    });

    public StrategyDataService(CorporateEventSync events, TotalReturnIndexSync index, SnapshotBuilder snapshots,
            SnapshotRunStore runs, MarketDataStore marketData, JobLockStore locks, Clock clock,
            @Value("${stockwash.my-strategy.data-sync-enabled:true}") boolean enabled) {
        this.events = events;
        this.index = index;
        this.snapshots = snapshots;
        this.runs = runs;
        this.marketData = marketData;
        this.locks = locks;
        this.clock = clock;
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
            try {
                start(dataDate, !lateWeekdayEvening());
            } catch (RuntimeException e) {
                log.warn("無法開始更新試算資料：{}", e.toString());
            }
        });
    }

    /**
     * 手動觸發（補第一次的 250 天）。每日選股或每週調整執行中回 409。
     * 快照已齊全時不執行，回傳一筆已完成的紀錄。
     */
    public Trigger trigger() {
        if (screenerOrTuningRunning()) {
            throw new ApiException(HttpStatus.CONFLICT, "SCREENER_PRIORITY", "每日選股或每週調整執行中，請稍後再試");
        }
        LocalDate dataDate = latestTradingDay();
        return start(dataDate, true);
    }

    public Optional<SnapshotRunStore.Run> run(long id) {
        return runs.find(id);
    }

    Trigger start(LocalDate dataDate, boolean bulk) {
        if (bulk) {
            bulkWanted.set(true);
        }
        return exclusive.start(session -> {
            runs.closeInterrupted(clock.instant());
            if (snapshots.missingDays(dataDate).isEmpty() && events.isCurrent(dataDate) && index.isCurrent(dataDate)) {
                bulkWanted.set(false);
                return new Trigger(runs.create(dataDate, SnapshotRunStore.Status.COMPLETED, "不需要執行",
                        "快照、公司事件與報酬指數都已是最新" + shortage(dataDate), clock.instant()), false);
            }
            SnapshotRunStore.Run run = runs.create(dataDate, SnapshotRunStore.Status.RUNNING, "開始", null,
                    clock.instant());
            session.launch(run.id(), () -> execute(run, bulk));
            return new Trigger(run, true);
        }, runId -> runs.find(runId).filter(r -> r.status() == SnapshotRunStore.Status.RUNNING)
                .map(r -> new Trigger(r, true)));
    }

    private LocalDate latestTradingDay() {
        List<LocalDate> days = marketData.tradingDays(TwDates.dataDate(clock), 1);
        if (days.isEmpty()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DATA_NOT_READY", "還沒有任何完整的交易日資料");
        }
        return days.get(0);
    }

    private boolean screenerOrTuningRunning() {
        return locks.isHeld(JobLockStore.SCREENER, STALE_AFTER) || locks.isHeld(JobLockStore.TUNING, STALE_AFTER);
    }

    /** 每日選股或每週調整要開始時，正在跑的更新在下一個檢查點停止。 */
    private boolean preempted() {
        return exclusive.stopping() || screenerOrTuningRunning();
    }

    private boolean lateWeekdayEvening() {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return TwDates.isWeekday(now.toLocalDate()) && !now.toLocalTime().isBefore(NO_BULK_AFTER);
    }

    private void execute(SnapshotRunStore.Run run, boolean bulk) {
        LocalDate dataDate = run.dataDate();
        BooleanSupplier cancelled = this::preempted;
        List<String> problems = new ArrayList<>();
        try {
            runs.step(run.id(), "公司事件");
            try {
                events.syncThrough(dataDate, cancelled);
            } catch (RuntimeException e) {
                rethrowIfLockLost(e);
                problems.add("公司事件：" + e.getMessage());
            }
            runs.step(run.id(), "報酬指數");
            try {
                index.syncThrough(dataDate, cancelled);
            } catch (RuntimeException e) {
                rethrowIfLockLost(e);
                problems.add("報酬指數：" + e.getMessage());
            }
            runs.step(run.id(), "快照");
            boolean all = bulkWanted.getAndSet(false) || bulk;
            SnapshotBuilder.Result result = snapshots.buildMissing(dataDate, all ? Integer.MAX_VALUE : 1, cancelled);
            if (!all && bulkWanted.getAndSet(false) && !cancelled.getAsBoolean()) {
                // 算最新一天的時候有人手動要補齊
                SnapshotBuilder.Result rest = snapshots.buildMissing(dataDate, Integer.MAX_VALUE, cancelled);
                result = new SnapshotBuilder.Result(result.built() + rest.built(), rest.missing());
            }
            String summary = "快照算好 " + result.built() + " 天，還缺 " + result.missing() + " 天" + shortage(dataDate);
            SnapshotRunStore.Status status = cancelled.getAsBoolean() ? SnapshotRunStore.Status.INTERRUPTED
                    : problems.isEmpty() ? SnapshotRunStore.Status.COMPLETED : SnapshotRunStore.Status.FAILED;
            String message = problems.isEmpty() ? summary : summary + "；" + String.join("；", problems);
            if (status == SnapshotRunStore.Status.INTERRUPTED) {
                message = "讓給每日選股或每週調整，下次接續。" + message;
            }
            runs.step(run.id(), "結束");
            runs.finish(run.id(), status, message, clock.instant());
            log.info("試算資料更新結束（資料日 {}）：{} {}", dataDate, status, message);
        } catch (RuntimeException | Error e) { // 包含 OutOfMemoryError，否則紀錄會一直停在 RUNNING
            rethrowIfLockLost(e);
            if (exclusive.stopping()) {
                log.warn("試算資料更新因服務關閉而中斷（執行編號 {}）", run.id());
                return;
            }
            log.error("試算資料更新失敗（執行編號 {}）", run.id(), e);
            runs.finish(run.id(), SnapshotRunStore.Status.FAILED, e.toString(), clock.instant());
        }
    }

    /** 日線歷史不夠 251 個交易日時，「還缺 0 天」會誤導：說明可用的只有幾天，要先補日線歷史。 */
    private String shortage(LocalDate dataDate) {
        int needed = snapshots.snapshotDays();
        int available = snapshots.targetDays(dataDate).size();
        return available < needed ? "；可用交易日只有 " + available + " 天，不足 " + needed + " 天，要先補日線歷史" : "";
    }

    private static void rethrowIfLockLost(Throwable e) {
        if (ExclusiveJob.isLockLost(e)) {
            throw (RuntimeException) e;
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
