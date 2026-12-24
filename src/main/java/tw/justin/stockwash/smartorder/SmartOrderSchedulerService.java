package tw.justin.stockwash.smartorder;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.persistence.SmartOrderRuleRepository;
import tw.justin.stockwash.persistence.SmartOrderTriggerLog;
import tw.justin.stockwash.persistence.SmartOrderTriggerLogRepository;
import tw.justin.stockwash.quote.QuoteService;
import tw.justin.stockwash.quote.QuoteStatus;
import tw.justin.stockwash.quote.QuoteView;
import tw.justin.stockwash.schedule.MarketHoursService;
import tw.justin.stockwash.smartorder.RuleCheckStore.Check;
import tw.justin.stockwash.smartorder.RuleCheckStore.Result;
import tw.justin.stockwash.smartorder.RuleCheckStore.Stage;

/**
 * 條件通知（智慧單）的兩個階段，台股、美股分開：
 *
 * <ol>
 * <li>收盤判斷：台股台北 15:15、美股台北 06:45（紐約前一天收盤）。只判斷自己市場的規則，
 * 條件成立就把 armedDate 設成該市場的下一個交易日；同一個交易日的資料只判斷一次（eod_judged_date）。
 * 只有收盤條件的規則在這裡直接通知。</li>
 * <li>盤中檢查：每 30 秒，先抓報價再判斷 armedDate 等於該市場今天（美股用紐約日期）的規則。</li>
 * </ol>
 *
 * <p>判斷都在同一個獨立的執行緒進行，不佔用排程執行緒，喚醒端點觸發的檢查也不會和排程同時進行。
 * 休眠錯過的收盤判斷，在啟動和喚醒時補做。
 */
@Service
public class SmartOrderSchedulerService {

    private static final Logger log = LoggerFactory.getLogger(SmartOrderSchedulerService.class);
    private static final List<String> MARKETS = List.of("TW", "US");
    /** 盤中檢查前最多等報價抓完多久。抓取一輪最多 40 秒。 */
    private static final Duration QUOTE_WAIT = Duration.ofSeconds(45);
    /** 喚醒時，距離上一次盤中檢查超過這個長度就立刻檢查一次。 */
    private static final Duration WAKE_CHECK_AFTER = Duration.ofSeconds(60);
    private static final LocalTime TW_EOD_AT = LocalTime.of(15, 15);
    private static final LocalTime US_EOD_AT = LocalTime.of(6, 45);

    static final String REASON_STALE = "報價已過期";
    static final String REASON_MISMATCH = "報價來源不一致";
    static final String REASON_STARTING = "後端剛啟動，報價更新中";
    static final String REASON_NO_TRADE = "今天還沒有成交";
    static final String REASON_NO_DATA = "沒有報價";

    private final SmartOrderRuleRepository smartOrderRuleRepository;
    private final SmartOrderTriggerLogRepository smartOrderTriggerLogRepository;
    private final ConditionEvaluator conditionEvaluator;
    private final MarketHoursService marketHoursService;
    private final TelegramNotifierService telegramNotifierService;
    private final QuoteService quoteService;
    private final RuleCheckStore checks;
    private final Clock clock;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "smart-order-check");
        thread.setDaemon(true);
        return thread;
    });
    /** 已經排了一次盤中檢查，還沒做完就不再排。 */
    private final AtomicBoolean intradayQueued = new AtomicBoolean();
    private final AtomicBoolean catchUpQueued = new AtomicBoolean();
    private volatile Long lastIntradayAt;
    private LongSupplier elapsedNanos = System::nanoTime;

    @Value("${stockwash.scheduler.enabled:true}")
    private boolean schedulerEnabled;

    public SmartOrderSchedulerService(SmartOrderRuleRepository smartOrderRuleRepository,
            SmartOrderTriggerLogRepository smartOrderTriggerLogRepository, ConditionEvaluator conditionEvaluator,
            MarketHoursService marketHoursService, TelegramNotifierService telegramNotifierService,
            QuoteService quoteService, RuleCheckStore checks, Clock clock) {
        this.smartOrderRuleRepository = smartOrderRuleRepository;
        this.smartOrderTriggerLogRepository = smartOrderTriggerLogRepository;
        this.conditionEvaluator = conditionEvaluator;
        this.marketHoursService = marketHoursService;
        this.telegramNotifierService = telegramNotifierService;
        this.quoteService = quoteService;
        this.checks = checks;
        this.clock = clock;
    }

    public boolean isEnabled() {
        return schedulerEnabled;
    }

    // ---------------------------------------------------------------- 排程 ----

    @Scheduled(cron = "0 15 15 * * MON-FRI", zone = "Asia/Taipei")
    public void eodEvaluationJobAfterTwClose() {
        if (schedulerEnabled) {
            worker.execute(() -> runEodSafely("TW"));
        }
    }

    @Scheduled(cron = "0 45 6 * * TUE-SAT", zone = "Asia/Taipei")
    public void eodEvaluationJobAfterUsClose() {
        if (schedulerEnabled) {
            worker.execute(() -> runEodSafely("US"));
        }
    }

    /** 盤中每 30 秒。只把工作交給判斷執行緒，排程執行緒立刻返回。 */
    @Scheduled(fixedRate = 30000)
    public void intradayCheckJob() {
        if (schedulerEnabled && marketHoursService.isAnyMarketOpen()) {
            queueIntraday();
        }
    }

    /**
     * 喚醒：盤中而且超過 60 秒沒有檢查就排一次盤中檢查，並補做錯過的收盤判斷。立刻返回。
     *
     * @return 是否排了工作
     */
    public boolean wake() {
        if (!schedulerEnabled) {
            return false;
        }
        if (marketHoursService.isAnyMarketOpen() && intradayDue()) {
            queueIntraday();
        }
        queueCatchUp();
        return true;
    }

    /** 啟動完成時補做休眠或重啟時錯過的收盤判斷。 */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (schedulerEnabled) {
            queueCatchUp();
        }
    }

    private void queueCatchUp() {
        if (catchUpQueued.compareAndSet(false, true)) {
            worker.execute(() -> {
                catchUpQueued.set(false);
                catchUpEod();
            });
        }
    }

    private boolean intradayDue() {
        Long last = lastIntradayAt;
        return last == null || elapsedNanos.getAsLong() - last >= WAKE_CHECK_AFTER.toNanos();
    }

    /**
     * 排一次盤中檢查。旗標要等檢查做完才清掉：如果一開始就清，到 {@code runIntraday} 記下檢查時間之前，
     * 同時進來的喚醒會再排一次，同一條規則就多送一則通知（2026-12-23 修正）。
     */
    private void queueIntraday() {
        if (intradayQueued.compareAndSet(false, true)) {
            try {
                worker.execute(() -> {
                    try {
                        runIntraday();
                    } catch (RuntimeException e) {
                        log.error("條件通知盤中檢查失敗", e);
                    } finally {
                        intradayQueued.set(false);
                    }
                });
            } catch (RuntimeException e) {
                intradayQueued.set(false); // 執行緒已關閉，沒有排進去
                throw e;
            }
        }
    }

    /** 啟動時與喚醒時：各市場最近一個該判斷的交易日還沒判斷的規則，補做一次。 */
    public void catchUpEod() {
        for (String market : MARKETS) {
            runEodSafely(market);
        }
    }

    private void runEodSafely(String market) {
        try {
            runEod(market);
        } catch (RuntimeException e) {
            log.error("{} 收盤判斷失敗", market, e);
        }
    }

    // ---------------------------------------------------------------- 收盤判斷 ----

    /**
     * 用最近一個已到判斷時間的交易日資料，判斷這個市場還沒判斷過那一天的規則。
     *
     * @return 判斷了幾條規則
     */
    public synchronized int runEod(String market) {
        LocalDate day = judgeableDay(market);
        int judged = 0;
        for (SmartOrderRule rule : smartOrderRuleRepository.findByActiveTrue()) {
            if (!belongsTo(rule, market) || day.equals(rule.getEodJudgedDate())) {
                continue;
            }
            try {
                evaluateRuleForEod(rule, day);
                judged++;
            } catch (RuntimeException e) {
                log.error("條件通知收盤判斷失敗（規則 id={}）：{}", rule.getId(), e.getMessage());
            }
        }
        if (judged > 0) {
            log.info("{} 收盤判斷完成：{} 條規則，資料日 {}", market, judged, day);
        }
        return judged;
    }

    /** 最近一個已經過了判斷時間的交易日：台股當天 15:15，美股隔天台北 06:45。 */
    LocalDate judgeableDay(String market) {
        Instant now = clock.instant();
        LocalDate day = marketHoursService.tradingDayOnOrBefore(market, marketHoursService.today(market));
        while (now.isBefore(eodAt(market, day))) {
            day = marketHoursService.tradingDayOnOrBefore(market, day.minusDays(1));
        }
        return day;
    }

    static Instant eodAt(String market, LocalDate tradingDay) {
        return "US".equals(market) ? tradingDay.plusDays(1).atTime(US_EOD_AT).atZone(ClockConfig.TAIPEI).toInstant()
                : tradingDay.atTime(TW_EOD_AT).atZone(ClockConfig.TAIPEI).toInstant();
    }

    private void evaluateRuleForEod(SmartOrderRule rule, LocalDate day) {
        String market = market(rule);
        List<SmartOrderCondition> eodConditions = SmartOrderConditionCodec.decode(rule.getEodConditionsJson());
        boolean armed = conditionEvaluator.evaluateGroup(eodConditions, rule.getConditionLogic(), market,
                rule.getCode(), null);
        Instant now = clock.instant();
        rule.setNotifiedCountToday(0);
        rule.setEodJudgedDate(day);
        rule.setArmedDate(armed ? marketHoursService.nextTradingDay(market, day) : null);
        rule.setUpdatedAt(now);
        smartOrderRuleRepository.save(rule);
        checks.record(rule.getId(), new Check(now, Stage.EOD, armed ? Result.MET : Result.NOT_MET, null, null, null));

        if (armed && SmartOrderConditionCodec.decode(rule.getIntradayConditionsJson()).isEmpty()) {
            tryNotify(rule, "EOD", eodConditions, null);
        }
    }

    // ---------------------------------------------------------------- 盤中檢查 ----

    /** 對盤中的市場先抓報價（最多等 45 秒），再判斷。測試直接呼叫。 */
    public void runIntraday() {
        lastIntradayAt = elapsedNanos.getAsLong();
        for (String market : MARKETS) {
            if (!marketHoursService.isOpen(market)) {
                continue;
            }
            CompletableFuture<Void> refresh = quoteService.refreshIfDue(market);
            try {
                refresh.get(QUOTE_WAIT.toSeconds(), TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("{} 報價沒有在 {} 秒內抓完，用現有的報價判斷", market, QUOTE_WAIT.toSeconds());
            }
            checkMarket(market);
        }
    }

    private synchronized void checkMarket(String market) {
        LocalDate today = marketHoursService.today(market);
        for (SmartOrderRule rule : smartOrderRuleRepository.findByActiveTrue()) {
            if (!belongsTo(rule, market) || !today.equals(rule.getArmedDate())) {
                continue;
            }
            try {
                evaluateRuleForIntraday(rule);
            } catch (RuntimeException e) {
                log.error("條件通知盤中判斷失敗（規則 id={}）：{}", rule.getId(), e.getMessage());
            }
        }
    }

    private void evaluateRuleForIntraday(SmartOrderRule rule) {
        List<SmartOrderCondition> intradayConditions = SmartOrderConditionCodec.decode(rule.getIntradayConditionsJson());
        if (intradayConditions.isEmpty()) {
            return;
        }
        String market = market(rule);
        QuoteView quote = null;
        if (rule.getCode() != null && ConditionEvaluator.needsQuote(intradayConditions)) {
            quote = quoteService.view(market, rule.getCode());
            if (quote.status() != QuoteStatus.OK) {
                skip(rule, quote, intradayConditions);
                return;
            }
        }
        boolean met = conditionEvaluator.evaluateGroup(intradayConditions, rule.getConditionLogic(), market,
                rule.getCode(), quote);
        checks.record(rule.getId(), new Check(clock.instant(), Stage.INTRADAY, met ? Result.MET : Result.NOT_MET,
                quote == null ? null : quote.price(), quote == null ? null : quote.tradeTime(), null));
        if (met) {
            tryNotify(rule, "INTRADAY", intradayConditions, quote);
        }
    }

    /** 報價不可靠，不判斷也不通知。過期、來源不一致時，同一條規則、同一種原因每天記一筆觸發紀錄，不佔通知次數。 */
    private void skip(SmartOrderRule rule, QuoteView quote, List<SmartOrderCondition> conditions) {
        String market = market(rule);
        String reason = switch (quote.status()) {
            case STALE -> quoteService.hasFetchedSinceStart(market) ? REASON_STALE : REASON_STARTING;
            case MISMATCH -> REASON_MISMATCH;
            case CLOSED -> REASON_NO_TRADE;
            default -> REASON_NO_DATA;
        };
        Instant now = clock.instant();
        checks.record(rule.getId(), new Check(now, Stage.INTRADAY, Result.SKIPPED, quote.price(), quote.tradeTime(),
                reason));
        if (!REASON_STALE.equals(reason) && !REASON_MISMATCH.equals(reason)) {
            return;
        }
        Instant startOfDay = marketHoursService.today(market).atStartOfDay(MarketHoursService.zone(market))
                .toInstant();
        if (smartOrderTriggerLogRepository.existsByRuleIdAndNotifyStatusAndErrorMessageAndTriggeredAtGreaterThanEqual(
                rule.getId(), "SKIPPED", reason, startOfDay)) {
            return;
        }
        smartOrderTriggerLogRepository.save(new SmartOrderTriggerLog(rule.getId(), now, "INTRADAY",
                SmartOrderConditionCodec.encode(conditions), "SKIPPED", reason, now).withRule(rule));
        log.info("條件通知「{}」不判斷：{}", rule.getName(), reason);
    }

    // ---------------------------------------------------------------- 通知 ----

    private void tryNotify(SmartOrderRule rule, String stage, List<SmartOrderCondition> matchedConditions,
            QuoteView quote) {
        if (rule.getNotifiedCountToday() >= rule.getMaxNotificationsPerDay()) {
            return;
        }
        String market = market(rule);
        String text = AlertMessage.build(rule, stage, matchedConditions,
                condition -> conditionEvaluator.currentValue(condition, market, rule.getCode(), quote), quote);
        boolean sent = telegramNotifierService.notifyAll(text);
        Instant now = clock.instant();
        rule.setNotifiedCountToday(rule.getNotifiedCountToday() + 1);
        rule.setLastTriggerDate(marketHoursService.today(market));
        rule.setUpdatedAt(now);
        smartOrderRuleRepository.save(rule);

        String snapshot = SmartOrderConditionCodec.encode(matchedConditions);
        smartOrderTriggerLogRepository.save(new SmartOrderTriggerLog(rule.getId(), now, stage, snapshot,
                sent ? "SENT" : "FAILED", sent ? null : "Telegram 傳送失敗或尚未綁定", now).withRule(rule));
        log.info("條件通知「{}」命中（{} 階段），通知狀態：{}", rule.getName(), stage, sent ? "SENT" : "FAILED");
    }

    // ---------------------------------------------------------------- 其他 ----

    /** 今天（該市場的當地日期）盤中條件會不會檢查。 */
    public boolean armedToday(SmartOrderRule rule) {
        return rule.getArmedDate() != null
                && rule.getArmedDate().equals(marketHoursService.today(market(rule)));
    }

    private static boolean belongsTo(SmartOrderRule rule, String market) {
        return market.equals(market(rule));
    }

    private static String market(SmartOrderRule rule) {
        return "US".equalsIgnoreCase(rule.getMarket()) ? "US" : "TW";
    }

    /** 測試用：等判斷執行緒把目前排著的工作做完。 */
    void awaitIdle() {
        try {
            Future<?> marker = worker.submit(() -> { });
            marker.get(120, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 測試用：換掉計算經過時間的方式，並忘掉上一次盤中檢查。 */
    void restart(LongSupplier elapsed) {
        elapsedNanos = elapsed;
        lastIntradayAt = null;
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
