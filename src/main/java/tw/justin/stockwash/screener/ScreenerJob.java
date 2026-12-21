package tw.justin.stockwash.screener;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.market.HistoryBackfill;
import tw.justin.stockwash.market.MarketDataService;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.market.SourceException;
import tw.justin.stockwash.market.TwDates;
import tw.justin.stockwash.scoring.HorizonScore;
import tw.justin.stockwash.scoring.ScoringService;
import tw.justin.stockwash.scoring.StandardScoreDto;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.scoring.TwScoringInput;
import tw.justin.stockwash.strategy.StrategyNotifier;
import tw.justin.stockwash.strategy.StrategyRollback;
import tw.justin.stockwash.strategy.StrategyStore;

/**
 * 每日篩選的流程：補齊市場資料 → 判斷先前的預測 → 選股並發布 → 清理舊資料 → 推播。
 * 每一步都可以重做：已存好的資料會跳過，清單和結果只會寫入一次。
 */
@Service
public class ScreenerJob {

    private static final Logger log = LoggerFactory.getLogger(ScreenerJob.class);
    private static final int SCORING_BATCH = 100;
    private static final int FUNDAMENTAL_ROWS = 30;
    private static final long DATABASE_WARNING_MB = 400;

    /** 流程的結果。failedSource 與 detail 只有沒發布清單時才有。 */
    public record Result(ScreenerRunStore.Status status, String failedSource, String detail) {
        static Result of(ScreenerRunStore.Status status) {
            return new Result(status, null, null);
        }
    }

    /** 回報進度，並確認這個工作還持有鎖。 */
    public interface Progress {
        void step(String step);

        /** 鎖被別人接手時丟出例外。 */
        void alive();
    }

    private final MarketDataService marketData;
    private final HistoryBackfill backfill;
    private final MarketDataStore marketDataStore;
    private final EligibilityService eligibility;
    private final TwScoringDataLoader dataLoader;
    private final ScoringService scoringService;
    private final OutcomeService outcomeService;
    private final ScreenerStore store;
    private final ScreenerRunStore runStore;
    private final ScreenerNotifier notifier;
    private final StrategyStore strategies;
    private final StrategyRollback rollback;
    private final StrategyNotifier strategyNotifier;
    private final ScreenerProperties properties;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public ScreenerJob(MarketDataService marketData, HistoryBackfill backfill, MarketDataStore marketDataStore,
            EligibilityService eligibility,
            TwScoringDataLoader dataLoader, ScoringService scoringService, OutcomeService outcomeService,
            ScreenerStore store, ScreenerRunStore runStore, ScreenerNotifier notifier, StrategyStore strategies,
            StrategyRollback rollback, StrategyNotifier strategyNotifier, ScreenerProperties properties,
            TransactionTemplate transaction, Clock clock) {
        this.marketData = marketData;
        this.backfill = backfill;
        this.marketDataStore = marketDataStore;
        this.eligibility = eligibility;
        this.dataLoader = dataLoader;
        this.scoringService = scoringService;
        this.outcomeService = outcomeService;
        this.store = store;
        this.runStore = runStore;
        this.notifier = notifier;
        this.strategies = strategies;
        this.rollback = rollback;
        this.strategyNotifier = strategyNotifier;
        this.properties = properties;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** 清單已經發布（或確定不會發布）之後，還有沒有要補做的事。 */
    public boolean hasFollowUp(LocalDate dataDate) {
        return store.day(dataDate).map(day -> ScreenerNotifier.canSend(day.notification())).orElse(false)
                || outcomeService.hasWork(dataDate) || strategyNotifier.hasUnsent();
    }

    public Result run(long runId, LocalDate dataDate, Progress progress) {
        if (store.day(dataDate).isPresent()) {
            progress.step("OUTCOMES");
            outcomeService.settle(dataDate, progress::alive);
            notify(dataDate, progress);
            return Result.of(ScreenerRunStore.Status.COMPLETED);
        }
        try {
            if (!collectHistory(dataDate, progress)) {
                settleQuietly(dataDate, progress);
                return dataDate.isBefore(LocalDate.now(clock)) ? Result.of(ScreenerRunStore.Status.NON_TRADING_DAY)
                        : new Result(ScreenerRunStore.Status.WAITING_SOURCE, "TWSE_PRICE", "兩個市場都還沒有當天的股價");
            }
        } catch (SourceException e) {
            settleQuietly(dataDate, progress);
            return failure(e);
        }
        progress.step("OUTCOMES");
        outcomeService.settle(dataDate, progress::alive);
        try {
            collectDaily(dataDate, progress);
        } catch (SourceException e) {
            return failure(e);
        }
        if (TwDates.isExpired(dataDate, clock)) {
            housekeeping(dataDate, progress);
            return Result.of(ScreenerRunStore.Status.EXPIRED);
        }
        publish(runId, dataDate, progress);
        housekeeping(dataDate, progress);
        notify(dataDate, progress);
        return Result.of(ScreenerRunStore.Status.COMPLETED);
    }

    private static Result failure(SourceException e) {
        return new Result(e.kind() == SourceException.Kind.FAILED ? ScreenerRunStore.Status.FAILED
                : ScreenerRunStore.Status.WAITING_SOURCE, e.source().name(), e.getMessage());
    }

    /** 當天的資料不齊時，股價已經到齊的日子仍然可以先判斷結果。 */
    private void settleQuietly(LocalDate dataDate, Progress progress) {
        progress.step("OUTCOMES");
        outcomeService.settle(dataDate, progress::alive);
    }

    // ---------------------------------------------------------------- 市場資料 ----

    /** @return false 代表資料日當天兩個市場都沒有股價 */
    private boolean collectHistory(LocalDate dataDate, Progress progress) {
        progress.step("PRICES");
        if (!marketData.ensurePrices(dataDate)) {
            return false;
        }
        int total = properties.backfillDays();
        // 資料日的融資融券最晚公布，留到 collectDaily
        int done = backfill.collect(dataDate, total, properties.marginBackfillDays(), progress::alive,
                days -> progress.step("BACKFILL " + days + "/" + total));
        if (done < total) {
            throw new IllegalStateException("來源只有 " + done + " 個交易日，湊不滿 " + total + " 個");
        }
        return true;
    }

    private void collectDaily(LocalDate dataDate, Progress progress) {
        for (Exchange exchange : Exchange.values()) {
            progress.step("MARGIN " + exchange);
            marketData.ensureMargin(exchange, dataDate);
            progress.step("FUNDAMENTAL " + exchange);
            marketData.ensureFundamentals(exchange, dataDate);
        }
        progress.step("MACRO");
        marketData.ensureMacro(dataDate);
        marketData.fillTrackedExtras(dataDate);
        progress.alive();
    }

    // ---------------------------------------------------------------- 選股與發布 ----

    private void publish(long runId, LocalDate dataDate, Progress progress) {
        rollback.check();
        StrategyStore.Version strategy = strategies.version(strategies.active().version()).orElseThrow();
        progress.step("SCORING");
        EligibilityService.Scan scan = eligibility.scan(dataDate);
        List<SignalSelector.Candidate> candidates = score(dataDate, scan.eligible(), strategy.params(), done -> {
            progress.alive();
            progress.step("SCORING " + done + "/" + scan.eligible().size());
        });
        List<SignalSelector.Candidate> longs = SignalSelector.select(Direction.LONG, candidates,
                strategy.params().entryThreshold());
        List<SignalSelector.Candidate> shorts = SignalSelector.select(Direction.SHORT, candidates,
                strategy.params().entryThreshold());

        progress.step("PUBLISHING");
        transaction.executeWithoutResult(tx -> {
            progress.alive(); // 同一個交易裡鎖住那一列，別人就不可能同時接手並發布
            store.publish(new ScreenerStore.Day(dataDate, strategy.version(), scan.scannedTwse(), scan.scannedTpex(),
                    scan.eligible().size(), Instant.now(clock), "PENDING"), runId, longs, shorts);
        });
        log.info("{} 篩選完成（策略 {}）：掃描 {} 檔、符合條件 {} 檔、偏多 {} 檔、偏空 {} 檔", dataDate,
                strategy.version(), scan.scannedTwse() + scan.scannedTpex(), scan.eligible().size(), longs.size(), shorts.size());
    }

    private List<SignalSelector.Candidate> score(LocalDate dataDate, List<ScreenerStore.Liquidity> eligible,
            StrategyParams params, Consumer<Integer> onBatch) {
        Map<String, ScreenerStore.Liquidity> byCode = eligible.stream()
                .collect(Collectors.toMap(ScreenerStore.Liquidity::code, row -> row));
        List<String> codes = byCode.keySet().stream().sorted(Comparator.naturalOrder()).toList();
        List<SignalSelector.Candidate> result = new ArrayList<>();
        for (int from = 0; from < codes.size(); from += SCORING_BATCH) {
            int to = Math.min(codes.size(), from + SCORING_BATCH);
            for (TwScoringInput input : dataLoader.load(codes.subList(from, to), dataDate)) {
                result.add(toCandidate(byCode.get(input.code()), input, params));
            }
            onBatch.accept(to);
        }
        return result;
    }

    private SignalSelector.Candidate toCandidate(ScreenerStore.Liquidity stock, TwScoringInput input,
            StrategyParams params) {
        StandardScoreDto score = scoringService.scoreTw(input, params);
        HorizonScore shortTerm = horizon(score, "SHORT");
        Long netShares = input.chips().isEmpty() ? null : input.chips().get(0).getInstitutionalNetShares();
        return new SignalSelector.Candidate(stock.code(), stock.name(), stock.exchange(), stock.close(),
                shortTerm.score(), horizon(score, "MID").score(),
                PriceMath.institutionalRatio(netShares, stock.close(), stock.closeTurnover()),
                shortTerm.dimensions(), PriceMath.expectedMovePct(input.prices()));
    }

    private static HorizonScore horizon(StandardScoreDto score, String name) {
        return score.horizons().stream().filter(h -> h.horizon().equals(name)).findFirst().orElseThrow();
    }

    // ---------------------------------------------------------------- 收尾 ----

    /** 清理失敗不影響已經發布的清單。 */
    private void housekeeping(LocalDate dataDate, Progress progress) {
        progress.step("CLEANUP");
        try {
            List<LocalDate> kept = marketDataStore.tradingDays(dataDate, properties.retentionDays());
            if (kept.size() == properties.retentionDays()) {
                marketDataStore.purgeBefore(kept.get(kept.size() - 1));
            }
            marketDataStore.purgeFundamentals(FUNDAMENTAL_ROWS);
            runStore.purgeBefore(dataDate.minusYears(1));
        } catch (RuntimeException e) {
            log.error("清理過期資料失敗", e);
        }
    }

    /** 推播失敗不影響清單。 */
    private void notify(LocalDate dataDate, Progress progress) {
        progress.step("NOTIFYING");
        progress.alive();
        try {
            notifier.send(dataDate, databaseWarning());
        } catch (RuntimeException e) {
            log.error("{} 的推播失敗", dataDate, e);
        }
        strategyNotifier.sendUnsent();
        progress.step("DONE");
    }

    private String databaseWarning() {
        long megabytes = store.databaseBytes().orElse(0L) / (1024 * 1024);
        log.info("資料庫大小：{} MB", megabytes);
        if (megabytes <= DATABASE_WARNING_MB) {
            return null;
        }
        log.warn("資料庫已使用 {} MB，免費方案的上限是 500 MB", megabytes);
        return "⚠ 資料庫已使用 " + megabytes + " MB（上限 500 MB）";
    }
}
