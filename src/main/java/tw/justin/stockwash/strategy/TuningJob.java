package tw.justin.stockwash.strategy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tw.justin.stockwash.market.HistoryBackfill;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.screener.ScreenerStore;
import tw.justin.stockwash.strategy.TuningRunStore.Decision;

/** 每週調整的流程：補歷史 → 回測目前版本和候選 → 決定要不要更換 → 推播。 */
@Service
public class TuningJob {

    private static final Logger log = LoggerFactory.getLogger(TuningJob.class);
    private static final long DATABASE_LIMIT_MB = 450;

    /** 回報進度，並確認可以繼續。 */
    interface Progress {
        void step(String step);

        /** 失去鎖，或要讓給每日選股時丟出例外。 */
        void check();

        /** 只確認還持有鎖。在交易裡呼叫會鎖住那一列。 */
        void alive();
    }

    /** 訊息會顯示在網頁。 */
    static final class TuningFailedException extends RuntimeException {
        TuningFailedException(String message) {
            super(message);
        }
    }

    private final HistoryBackfill backfill;
    private final MarketDataStore marketData;
    private final ScreenerStore database;
    private final BacktestLoader loader;
    private final StrategyStore strategies;
    private final TuningRunStore runs;
    private final StrategyNotifier notifier;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public TuningJob(HistoryBackfill backfill, MarketDataStore marketData, ScreenerStore database,
            BacktestLoader loader, StrategyStore strategies, TuningRunStore runs, StrategyNotifier notifier,
            TransactionTemplate transaction, Clock clock) {
        this.backfill = backfill;
        this.marketData = marketData;
        this.database = database;
        this.loader = loader;
        this.strategies = strategies;
        this.runs = runs;
        this.notifier = notifier;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** @param started 執行開始時啟用中的版本 */
    void run(TuningRunStore.Run run, StrategyStore.Activation started, Progress progress) {
        TuningSettings settings = run.settings();
        int required = settings.requiredDays();
        if (run.dataDate() == null || !collect(run.dataDate(), required, progress)) {
            runs.complete(run.id(), Decision.INSUFFICIENT_DATA, null, null, Instant.now(clock));
            log.info("每週調整：歷史不足 {} 個交易日，不更換", required);
            return;
        }
        List<LocalDate> days = new ArrayList<>(marketData.tradingDays(run.dataDate(), required));
        Collections.reverse(days);
        BacktestData data = loader.load(new BacktestCalendar(days, settings), settings.costPct(), (done, total) -> {
            progress.check();
            progress.step("BACKTEST " + done + "/" + total);
        });

        StrategyStore.Version base = strategies.version(started.version()).orElseThrow();
        List<CandidateGenerator.Candidate> candidates = CandidateGenerator.generate(base.params(),
                strategies.versions().stream().map(StrategyStore.Version::params).toList());
        progress.step("COMPARE");
        Tuner.Outcome outcome = Tuner.tune(data, base.params(), candidates, settings, progress::check);
        transaction.executeWithoutResult(tx -> {
            progress.alive();
            decide(run, started, base, outcome);
        });
        runs.purgeStartedBefore(ZonedDateTime.now(clock).minusYears(1).toInstant());
        notifier.sendUnsent();
    }

    /** @return false 代表來源沒有足夠的歷史 */
    private boolean collect(LocalDate dataDate, int required, Progress progress) {
        progress.step("BACKFILL");
        return backfill.collect(dataDate, required, 0, progress::check, done -> {
            progress.step("BACKFILL " + done + "/" + required);
            long megabytes = database.databaseBytes().orElse(0L) / (1024 * 1024);
            if (megabytes > DATABASE_LIMIT_MB) {
                throw new TuningFailedException(
                        "資料庫已使用 " + megabytes + " MB，超過 " + DATABASE_LIMIT_MB + " MB，停止補歷史");
            }
        }) == required;
    }

    /** 新版本、啟用紀錄、執行結果在同一個交易寫入。鎖住設定之後才檢查，執行途中的變更一定看得到。 */
    private void decide(TuningRunStore.Run run, StrategyStore.Activation started, StrategyStore.Version base,
            Tuner.Outcome outcome) {
        Instant now = Instant.now(clock);
        boolean enabled = strategies.lockSettings();
        Decision decision;
        String adopted = null;
        if (outcome.checks().isEmpty()) {
            decision = Decision.KEPT_NO_BETTER_CANDIDATE;
        } else if (!outcome.passed()) {
            decision = Decision.KEPT_CHECK_FAILED;
        } else if (!enabled) {
            decision = Decision.KEPT_AUTO_UPDATE_OFF;
        } else if (strategies.active().id() != started.id()) {
            decision = Decision.KEPT_CHANGED_DURING_RUN;
        } else {
            decision = Decision.ADOPTED;
            Tuner.Evaluation best = outcome.best();
            adopted = strategies.addVersion(base.version(), best.changeSummary(), best.params(), now).version();
            strategies.activate(adopted, base.version(), StrategyStore.Source.AUTO_ADOPT,
                    StrategyTexts.adopted(base, adopted, best, outcome.current()), now);
        }
        runs.saveResults(run.id(), outcome);
        runs.complete(run.id(), decision, adopted, outcome, now);
        log.info("每週調整完成：{}，目前版本 {}，候選 {}（{} 個），換上 {}", decision, base.version(),
                outcome.best() == null ? "無" : outcome.best().changeSummary(), outcome.candidatesTested(), adopted);
    }
}
