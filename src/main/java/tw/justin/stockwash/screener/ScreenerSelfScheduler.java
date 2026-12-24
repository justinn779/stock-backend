package tw.justin.stockwash.screener;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 後端自己在台北時間觸發每日篩選，不再只靠 GitHub 排程（GitHub 常延後好幾個小時）。
 * 時間和 daily-screener.yml 相同節奏：平日 22:10、22:50、23:40，以及隔天 06:40（最後一次機會）。
 * GitHub workflow 留著當備援：兩邊都呼叫 {@link ScreenerRunService#trigger()}，正在跑時會沿用同一筆，已完成就不重做。
 *
 * <p>Spring 排程只有一條執行緒，所以這裡只把工作交給自己的執行緒；上一次還在追蹤時，這一次跳過。
 * 追蹤的做法照 run-job.sh：每分鐘看一次進度，幾次沒有變化就重新觸發（服務重啟後會接手）；
 * 來源失敗等 3 分鐘再觸發，最多 10 次、4 小時；「尚未公布」留給下一次排程，最後一次機會仍未公布就記錯誤。
 */
@Service
public class ScreenerSelfScheduler {

    private static final Logger log = LoggerFactory.getLogger(ScreenerSelfScheduler.class);
    static final String ZONE = "Asia/Taipei";
    static final String EVENING = "0 10,50 22 * * MON-FRI";
    static final String LATE_EVENING = "0 40 23 * * MON-FRI";
    static final String LAST_CHANCE = "0 40 6 * * TUE-SAT";

    /** 一次追蹤的結果。 */
    enum Outcome {
        /** 清單已發布，或這個資料日不會再有清單（非交易日、過了開盤）。 */
        SETTLED,
        /** 來源尚未公布，下一次排程再試。 */
        WAIT_NEXT,
        /** 最後一次機會仍未公布。 */
        MISSED,
        FAILED,
        /** 上一次還在追蹤，或排程關閉。 */
        SKIPPED
    }

    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    record Timing(Duration poll, int stuckPolls, Duration sourceRetry, int maxSourceRetries, Duration deadline) {
        static final Timing DEFAULT = new Timing(Duration.ofMinutes(1), 5, Duration.ofMinutes(3), 10,
                Duration.ofHours(4));
    }

    private final ScreenerRunService runs;
    private final ScreenerRunStore runStore;
    private final Clock clock;
    private final boolean enabled;
    private final Timing timing;
    private final Sleeper sleeper;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "screener-self-schedule");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public ScreenerSelfScheduler(ScreenerRunService runs, ScreenerRunStore runStore, Clock clock,
            @Value("${stockwash.screener.self-schedule:${stockwash.scheduler.enabled:true}}") boolean enabled) {
        this(runs, runStore, clock, enabled, Timing.DEFAULT, duration -> Thread.sleep(duration.toMillis()));
    }

    ScreenerSelfScheduler(ScreenerRunService runs, ScreenerRunStore runStore, Clock clock, boolean enabled,
            Timing timing, Sleeper sleeper) {
        this.runs = runs;
        this.runStore = runStore;
        this.clock = clock;
        this.enabled = enabled;
        this.timing = timing;
        this.sleeper = sleeper;
    }

    @Scheduled(cron = EVENING, zone = ZONE)
    public void evening() {
        start(false);
    }

    @Scheduled(cron = LATE_EVENING, zone = ZONE)
    public void lateEvening() {
        start(false);
    }

    @Scheduled(cron = LAST_CHANCE, zone = ZONE)
    public void lastChance() {
        start(true);
    }

    /** 交給背景執行緒，馬上回來。回傳 false 代表沒有開始（關閉中，或上一次還在追蹤）。 */
    boolean start(boolean lastChance) {
        if (!enabled) {
            return false;
        }
        if (!busy.compareAndSet(false, true)) {
            log.info("每日篩選自動觸發：上一次還在追蹤，這次跳過");
            return false;
        }
        try {
            worker.execute(() -> {
                try {
                    follow(lastChance);
                } finally {
                    busy.set(false);
                }
            });
        } catch (RuntimeException e) {
            busy.set(false);
            throw e;
        }
        return true;
    }

    /** 觸發並等到結束（在背景執行緒呼叫；測試直接呼叫）。 */
    Outcome follow(boolean lastChance) {
        Instant started = clock.instant();
        int sourceRetries = 0;
        try {
            while (true) {
                ScreenerRunStore.Run run = untilDone(runs.trigger().run());
                if (run.status() == ScreenerRunStore.Status.FAILED && run.failedSource() != null
                        && sourceRetries < timing.maxSourceRetries()
                        && Duration.between(started, clock.instant()).plus(timing.sourceRetry())
                                .compareTo(timing.deadline()) < 0) {
                    sourceRetries++;
                    log.warn("每日篩選自動觸發：來源 {} 失敗，{} 分鐘後再觸發（第 {} 次，最多 {} 次）", run.failedSource(),
                            timing.sourceRetry().toMinutes(), sourceRetries, timing.maxSourceRetries());
                    sleeper.sleep(timing.sourceRetry());
                    continue;
                }
                return report(run, lastChance);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.info("每日篩選自動觸發：服務關閉，停止追蹤");
            return Outcome.SKIPPED;
        } catch (RuntimeException e) {
            log.error("每日篩選自動觸發失敗", e);
            return Outcome.FAILED;
        }
    }

    /** 每分鐘看一次；進度幾次沒有變化就重新觸發：還在跑會回同一筆，服務重啟過會接手。 */
    private ScreenerRunStore.Run untilDone(ScreenerRunStore.Run run) throws InterruptedException {
        int unchanged = 0;
        while (run.status() == ScreenerRunStore.Status.RUNNING) {
            sleeper.sleep(timing.poll());
            ScreenerRunStore.Run latest = runStore.find(run.id()).orElse(run);
            unchanged = Objects.equals(latest.step(), run.step()) && latest.status() == run.status() ? unchanged + 1 : 0;
            run = latest;
            if (unchanged >= timing.stuckPolls()) {
                run = runs.trigger().run();
                unchanged = 0;
            }
        }
        return run;
    }

    private Outcome report(ScreenerRunStore.Run run, boolean lastChance) {
        switch (run.status()) {
            case COMPLETED, NON_TRADING_DAY, EXPIRED -> {
                log.info("每日篩選自動觸發：資料日 {} {}", run.dataDate(), run.status());
                return Outcome.SETTLED;
            }
            case WAITING_SOURCE -> {
                if (lastChance) {
                    log.error("每日篩選自動觸發：到開盤前仍未公布或不完整的來源 {}，資料日 {} 沒有清單", run.failedSource(),
                            run.dataDate());
                    return Outcome.MISSED;
                }
                log.info("每日篩選自動觸發：來源 {} 尚未公布，下一次排程再試", run.failedSource());
                return Outcome.WAIT_NEXT;
            }
            default -> {
                log.error("每日篩選自動觸發：資料日 {} {}，來源 {}", run.dataDate(), run.status(), run.failedSource());
                return Outcome.FAILED;
            }
        }
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
