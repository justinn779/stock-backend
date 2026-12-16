package tw.justin.stockwash.strategy;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.job.ExclusiveJob;
import tw.justin.stockwash.job.JobLockStore;
import tw.justin.stockwash.market.MarketHttpClient;
import tw.justin.stockwash.market.SourceException;
import tw.justin.stockwash.market.TwDates;
import tw.justin.stockwash.screener.ScreenerProperties;
import tw.justin.stockwash.strategy.TuningRunStore.Status;

/** 觸發每週調整，在背景執行。和每日選股用不同的鎖，而且永遠讓給每日選股。 */
@Service
public class TuningRunService {

    private static final Logger log = LoggerFactory.getLogger(TuningRunService.class);
    private static final LocalTime SCREENER_FROM = LocalTime.of(21, 30);
    private static final LocalTime SCREENER_TO = LocalTime.of(9, 0);

    /** @param active true 代表工作正在執行（剛開始，或原本就在跑） */
    public record Trigger(TuningRunStore.Run run, boolean active) {
    }

    /** 要讓給每日選股，這次停止。 */
    private static final class YieldException extends RuntimeException {
        YieldException() {
            super("讓給每日選股");
        }
    }

    private final TuningJob job;
    private final TuningRunStore runs;
    private final StrategyStore strategies;
    private final StrategyProperties properties;
    private final ScreenerProperties screener;
    private final MarketHttpClient marketHttp;
    private final JobLockStore locks;
    private final Clock clock;
    private final ExclusiveJob exclusive;
    private volatile Long currentRun;

    public TuningRunService(TuningJob job, TuningRunStore runs, StrategyStore strategies,
            StrategyProperties properties, ScreenerProperties screener, MarketHttpClient marketHttp,
            JobLockStore locks, Clock clock) {
        if (properties.tuningSettings().requiredDays() > screener.retentionDays()) {
            throw new IllegalArgumentException("回測需要的歷史超過保留天數 " + screener.retentionDays());
        }
        this.job = job;
        this.runs = runs;
        this.strategies = strategies;
        this.properties = properties;
        this.screener = screener;
        this.marketHttp = marketHttp;
        this.locks = locks;
        this.clock = clock;
        this.exclusive = new ExclusiveJob("strategy-tuning", JobLockStore.TUNING, locks, screener.staleAfter());
    }

    /** @return 空的代表現在要讓給每日選股 */
    public Optional<Trigger> trigger() {
        if (screenerHasPriority()) {
            return Optional.empty();
        }
        return Optional.of(exclusive.start(this::startOrReuse, runId -> runs.find(runId)
                .filter(run -> run.status() == Status.RUNNING).map(run -> new Trigger(run, true))));
    }

    private boolean screenerHasPriority() {
        return isScreenerTime(ZonedDateTime.now(clock)) || locks.isHeld(JobLockStore.SCREENER, screener.staleAfter());
    }

    /** 平日 21:30 到隔天 09:00。 */
    static boolean isScreenerTime(ZonedDateTime taipei) {
        LocalTime time = taipei.toLocalTime();
        DayOfWeek today = taipei.getDayOfWeek();
        return !time.isBefore(SCREENER_FROM) && TwDates.isWeekday(taipei.toLocalDate())
                || time.isBefore(SCREENER_TO) && today != DayOfWeek.SUNDAY && today != DayOfWeek.MONDAY;
    }

    private Trigger startOrReuse(ExclusiveJob.Session session) {
        Instant now = Instant.now(clock);
        runs.closeInterrupted(now);
        LocalDate dataDate = runs.latestCompleteDay().orElse(null);
        StrategyStore.Activation active = strategies.active();
        TuningSettings settings = properties.tuningSettings();
        if (dataDate != null) {
            Optional<TuningRunStore.Run> done = runs.completed(dataDate)
                    .filter(run -> isSettled(run, active.version(), settings));
            if (done.isPresent()) {
                return new Trigger(done.get(), false);
            }
        }
        TuningRunStore.Run run = runs.create(dataDate, active.version(), settings, now);
        session.launch(run.id(), () -> execute(run, active, session));
        return new Trigger(run, true);
    }

    /** 這次執行之後的版本就是目前版本，而且設定沒變，重跑也會得到相同結果。週六換上新版本後，週日不會再換一次。 */
    private static boolean isSettled(TuningRunStore.Run run, String activeVersion, TuningSettings settings) {
        String after = run.adoptedVersion() == null ? run.baseVersion() : run.adoptedVersion();
        return after.equals(activeVersion) && run.settings().equals(settings);
    }

    private void execute(TuningRunStore.Run run, StrategyStore.Activation active, ExclusiveJob.Session session) {
        log.info("每週調整開始：資料日 {}，目前版本 {}（執行編號 {}）", run.dataDate(), active.version(), run.id());
        currentRun = run.id();
        TuningJob.Progress progress = new TuningJob.Progress() {
            @Override
            public void step(String step) {
                runs.step(run.id(), step);
            }

            @Override
            public void check() {
                session.alive();
                if (screenerHasPriority()) {
                    throw new YieldException();
                }
            }

            @Override
            public void alive() {
                session.alive();
            }
        };
        long start = System.nanoTime();
        try {
            marketHttp.patiently(() -> {
                job.run(run, active, progress);
                return null;
            }, this::screenerHasPriority);
            log.info("每週調整結束（執行編號 {}），共 {} 秒", run.id(), (System.nanoTime() - start) / 1_000_000_000);
        } catch (YieldException | CancellationException e) {
            log.info("每週調整停止，讓給每日選股（執行編號 {}）", run.id());
            stop(run, Status.INTERRUPTED, "讓給每日選股，下次會從已補好的歷史接續");
        } catch (RuntimeException | Error e) { // 包含 OutOfMemoryError，否則紀錄會一直停在 RUNNING
            if (ExclusiveJob.isLockLost(e)) {
                throw e;
            }
            if (exclusive.stopping()) {
                log.warn("每週調整因服務關閉而中斷（執行編號 {}）", run.id());
                return; // shutdown() 會寫入狀態
            }
            log.error("每週調整失敗（執行編號 {}）", run.id(), e);
            stop(run, Status.FAILED, publicMessage(e));
        } finally {
            currentRun = null;
        }
    }

    private void stop(TuningRunStore.Run run, Status status, String message) {
        runs.stop(run.id(), status, message, Instant.now(clock));
    }

    private static String publicMessage(Throwable e) {
        if (e instanceof SourceException source) {
            return "來源 " + source.source() + " 無法取得或不完整，已補好的歷史會保留";
        }
        return e instanceof TuningJob.TuningFailedException ? e.getMessage() : "發生未預期的錯誤";
    }

    @PreDestroy
    void shutdown() {
        Long runId = currentRun;
        exclusive.shutdown();
        if (runId != null) {
            runs.stop(runId, Status.INTERRUPTED, "服務重新啟動，執行中斷", Instant.now(clock));
        }
    }
}
