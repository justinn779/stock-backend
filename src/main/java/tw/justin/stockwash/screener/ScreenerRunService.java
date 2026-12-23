package tw.justin.stockwash.screener;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.job.ExclusiveJob;
import tw.justin.stockwash.mystrategy.StrategyDataService;
import tw.justin.stockwash.mystrategy.TrialService;
import tw.justin.stockwash.job.JobLockStore;
import tw.justin.stockwash.market.MarketHttpClient;
import tw.justin.stockwash.market.TwDates;

/** 觸發每日篩選：決定資料日、確保同時只有一個工作，並在背景執行。 */
@Service
public class ScreenerRunService {

    private static final Logger log = LoggerFactory.getLogger(ScreenerRunService.class);
    /** 這些狀態代表那個資料日不會再有新的清單。 */
    private static final Set<ScreenerRunStore.Status> SETTLED = EnumSet.of(ScreenerRunStore.Status.COMPLETED,
            ScreenerRunStore.Status.NON_TRADING_DAY, ScreenerRunStore.Status.EXPIRED);

    /** @param active true 代表工作正在執行（剛開始，或原本就在跑） */
    public record Trigger(ScreenerRunStore.Run run, boolean active) {
    }

    private final ScreenerJob job;
    private final ScreenerRunStore runStore;
    private final ScreenerStore store;
    private final ScreenerProperties properties;
    private final MarketHttpClient marketHttp;
    private final Clock clock;
    private final ExclusiveJob exclusive;
    private final StrategyDataService strategyData;
    private final TrialService trials;

    public ScreenerRunService(ScreenerJob job, ScreenerRunStore runStore, ScreenerStore store,
            ScreenerProperties properties, MarketHttpClient marketHttp, JobLockStore locks, Clock clock,
            StrategyDataService strategyData, TrialService trials) {
        this.strategyData = strategyData;
        this.trials = trials;
        this.job = job;
        this.runStore = runStore;
        this.store = store;
        this.properties = properties;
        this.marketHttp = marketHttp;
        this.clock = clock;
        this.exclusive = new ExclusiveJob("screener", JobLockStore.SCREENER, locks, properties.staleAfter());
    }

    public Trigger trigger() {
        return exclusive.start(this::startOrReuse, runId -> runStore.find(runId)
                .filter(run -> run.status() == ScreenerRunStore.Status.RUNNING).map(run -> new Trigger(run, true)));
    }

    private Trigger startOrReuse(ExclusiveJob.Session session) {
        runStore.closeInterrupted(Instant.now(clock));
        store.abandonInterruptedNotifications();
        LocalDate dataDate = TwDates.dataDate(clock);
        Optional<ScreenerRunStore.Run> last = runStore.latest(dataDate);
        boolean settled = last.isPresent()
                && (SETTLED.contains(last.get().status()) || store.day(dataDate).isPresent());
        if (settled && !job.hasFollowUp(dataDate)) {
            return new Trigger(last.get(), false);
        }
        ScreenerRunStore.Run run = runStore.create(dataDate, Instant.now(clock));
        trials.yieldToScreener();
        session.launch(run.id(), () -> execute(run, session));
        return new Trigger(run, true);
    }

    private void execute(ScreenerRunStore.Run run, ExclusiveJob.Session session) {
        log.info("每日篩選開始：資料日 {}（執行編號 {}）", run.dataDate(), run.id());
        ScreenerJob.Progress progress = new ScreenerJob.Progress() {
            @Override
            public void step(String step) {
                runStore.step(run.id(), step);
            }

            @Override
            public void alive() {
                session.alive();
            }
        };
        try {
            ScreenerJob.Result result = marketHttp
                    .patiently(() -> job.run(run.id(), run.dataDate(), progress));
            runStore.finish(run.id(), result.status(), result.failedSource(), result.detail(), Instant.now(clock));
            if (result.failedSource() == null) {
                log.info("每日篩選結束：{} {}", run.dataDate(), result.status());
                if (result.status() == ScreenerRunStore.Status.COMPLETED) {
                    // 007：清單已發布；更新試算資料的工作會等這裡放掉鎖之後才開始
                    strategyData.afterScreenerPublished(run.dataDate());
                }
            } else {
                log.warn("每日篩選沒有發布清單：{} {}，來源 {}，原因：{}", run.dataDate(), result.status(),
                        result.failedSource(), result.detail());
            }
        } catch (RuntimeException | Error e) { // 包含 OutOfMemoryError，否則紀錄會一直停在 RUNNING
            if (ExclusiveJob.isLockLost(e)) {
                throw e;
            }
            if (exclusive.stopping()) {
                // 保留 RUNNING，排程才會重新觸發並接手；寫成 FAILED 就不會再試
                log.warn("每日篩選因服務關閉而中斷（執行編號 {}）", run.id());
                return;
            }
            log.error("每日篩選失敗（執行編號 {}）", run.id(), e);
            runStore.finish(run.id(), ScreenerRunStore.Status.FAILED, null, e.toString(), Instant.now(clock));
        }
    }

    @PreDestroy
    void shutdown() {
        exclusive.shutdown();
    }
}
