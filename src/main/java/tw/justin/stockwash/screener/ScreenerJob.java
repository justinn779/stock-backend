package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.market.MarketDataService;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.market.SourceException;
import tw.justin.stockwash.market.TwDates;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.scoring.HorizonScore;
import tw.justin.stockwash.scoring.ScoringService;
import tw.justin.stockwash.scoring.StandardScoreDto;
import tw.justin.stockwash.scoring.TwScoringInput;

/**
 * 每日篩選的流程：補齊市場資料 → 判斷先前的預測 → 選股並發布 → 清理舊資料 → 推播。
 * 每一步都可以重做：已存好的資料會跳過，清單和結果只會寫入一次。
 */
@Service
public class ScreenerJob {

    public static final String STRATEGY_VERSION = "v1";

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
    private final MarketDataStore marketDataStore;
    private final EligibilityService eligibility;
    private final TwScoringDataLoader dataLoader;
    private final ScoringService scoringService;
    private final OutcomeService outcomeService;
    private final ScreenerStore store;
    private final ScreenerRunStore runStore;
    private final ScreenerNotifier notifier;
    private final ScreenerProperties properties;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public ScreenerJob(MarketDataService marketData, MarketDataStore marketDataStore, EligibilityService eligibility,
            TwScoringDataLoader dataLoader, ScoringService scoringService, OutcomeService outcomeService,
            ScreenerStore store, ScreenerRunStore runStore, ScreenerNotifier notifier, ScreenerProperties properties,
            TransactionTemplate transaction, Clock clock) {
        this.marketData = marketData;
        this.marketDataStore = marketDataStore;
        this.eligibility = eligibility;
        this.dataLoader = dataLoader;
        this.scoringService = scoringService;
        this.outcomeService = outcomeService;
        this.store = store;
        this.runStore = runStore;
        this.notifier = notifier;
        this.properties = properties;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** 清單已經發布（或確定不會發布）之後，還有沒有要補做的事。 */
    public boolean hasFollowUp(LocalDate dataDate) {
        return store.day(dataDate).map(day -> ScreenerNotifier.canSend(day.notification())).orElse(false)
                || outcomeService.hasWork(dataDate);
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

    /**
     * 由新到舊補齊股價、法人和融資融券，直到湊滿需要的交易日數。已完成的日子會跳過。
     *
     * @return false 代表資料日當天兩個市場都沒有股價
     */
    private boolean collectHistory(LocalDate dataDate, Progress progress) {
        progress.step("PRICES");
        if (!marketData.ensurePrices(dataDate)) {
            return false;
        }
        int total = properties.backfillDays();
        LocalDate oldest = dataDate.minusDays(total * 2L + 60);
        Set<LocalDate> finished = marketDataStore.fullyCollectedDays(oldest, dataDate, properties.marginBackfillDays());
        int done = 0;
        for (LocalDate date = dataDate; done < total; date = TwDates.previousWeekday(date)) {
            if (date.isBefore(oldest)) {
                throw new IllegalStateException("往前找到 " + oldest + " 仍湊不滿 " + total + " 個交易日");
            }
            if (finished.contains(date)) {
                done++;
                continue;
            }
            progress.alive();
            if (!marketData.ensurePrices(date)) {
                continue;
            }
            for (Exchange exchange : Exchange.values()) {
                marketData.ensureInstitutional(exchange, date);
            }
            // 資料日的融資融券最晚公布，留到 collectDaily，這裡只補較早的日子
            if (done > 0 && done < properties.marginBackfillDays()) {
                for (Exchange exchange : Exchange.values()) {
                    marketData.ensureMargin(exchange, date);
                }
            }
            done++;
            progress.step("BACKFILL " + done + "/" + total);
        }
        LocalDate windowStart = marketDataStore.tradingDays(dataDate, total).get(total - 1);
        int deleted = marketDataStore.deleteChipOutsideTradingDays(windowStart);
        if (deleted > 0) {
            log.info("刪除日期不是交易日的台股籌碼資料 {} 筆", deleted);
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
        progress.step("SCORING");
        EligibilityService.Scan scan = eligibility.scan(dataDate);
        List<SignalSelector.Candidate> candidates = score(dataDate, scan.eligible(), done -> {
            progress.alive();
            progress.step("SCORING " + done + "/" + scan.eligible().size());
        });
        List<SignalSelector.Candidate> longs = SignalSelector.select(Direction.LONG, candidates);
        List<SignalSelector.Candidate> shorts = SignalSelector.select(Direction.SHORT, candidates);

        progress.step("PUBLISHING");
        transaction.executeWithoutResult(tx -> {
            progress.alive(); // 同一個交易裡鎖住那一列，別人就不可能同時接手並發布
            store.publish(new ScreenerStore.Day(dataDate, STRATEGY_VERSION, scan.scannedTwse(), scan.scannedTpex(),
                    scan.eligible().size(), Instant.now(clock), "PENDING"), runId, longs, shorts);
        });
        log.info("{} 篩選完成：掃描 {} 檔、符合條件 {} 檔、偏多 {} 檔、偏空 {} 檔", dataDate,
                scan.scannedTwse() + scan.scannedTpex(), scan.eligible().size(), longs.size(), shorts.size());
    }

    private List<SignalSelector.Candidate> score(LocalDate dataDate, List<ScreenerStore.Liquidity> eligible,
            Consumer<Integer> onBatch) {
        Map<String, ScreenerStore.Liquidity> byCode = eligible.stream()
                .collect(Collectors.toMap(ScreenerStore.Liquidity::code, row -> row));
        List<String> codes = byCode.keySet().stream().sorted(Comparator.naturalOrder()).toList();
        List<SignalSelector.Candidate> result = new ArrayList<>();
        for (int from = 0; from < codes.size(); from += SCORING_BATCH) {
            int to = Math.min(codes.size(), from + SCORING_BATCH);
            for (TwScoringInput input : dataLoader.load(codes.subList(from, to), dataDate)) {
                result.add(toCandidate(byCode.get(input.code()), input));
            }
            onBatch.accept(to);
        }
        return result;
    }

    private SignalSelector.Candidate toCandidate(ScreenerStore.Liquidity stock, TwScoringInput input) {
        StandardScoreDto score = scoringService.scoreTw(input);
        HorizonScore shortTerm = horizon(score, "SHORT");
        return new SignalSelector.Candidate(stock.code(), stock.name(), stock.exchange(), stock.close(),
                shortTerm.score(), horizon(score, "MID").score(), institutionalRatio(stock, input),
                shortTerm.dimensions(), PriceMath.expectedMovePct(input.prices()));
    }

    private static HorizonScore horizon(StandardScoreDto score, String name) {
        return score.horizons().stream().filter(h -> h.horizon().equals(name)).findFirst().orElseThrow();
    }

    /** 三大法人買賣超股數 × 收盤價 ÷ 成交金額。來源只有股數，所以用收盤價換算金額。 */
    private static BigDecimal institutionalRatio(ScreenerStore.Liquidity stock, TwScoringInput input) {
        ChipMetric chip = input.chips().isEmpty() ? null : input.chips().get(0);
        if (chip == null || chip.getInstitutionalNetShares() == null || stock.closeTurnover() == 0) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(chip.getInstitutionalNetShares()).multiply(stock.close())
                .divide(BigDecimal.valueOf(stock.closeTurnover()), 10, RoundingMode.HALF_UP);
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
