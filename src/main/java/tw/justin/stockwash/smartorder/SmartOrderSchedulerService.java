package tw.justin.stockwash.smartorder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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

/**
 * 智慧單兩階段評估：
 * 1) 每日收盤後跑一次 eodEvaluationJob，用盤後資料決定每條規則今天要不要「武裝」（armedDate=今天），
 *    順便重置 notifiedCountToday（每天的額度在這裡統一重置，因為這個 job 本身就是每日一次的時間界線）。
 *    純隔日規則（沒有即時條件）武裝成立當下就直接判斷觸發，不用等盤中。
 * 2) 盤中每 30 秒跑 intradayCheckJob，只處理 armedDate=今天 的規則，省資源。
 */
@Service
public class SmartOrderSchedulerService {

    private static final Logger log = LoggerFactory.getLogger(SmartOrderSchedulerService.class);

    private final SmartOrderRuleRepository smartOrderRuleRepository;
    private final SmartOrderTriggerLogRepository smartOrderTriggerLogRepository;
    private final ConditionEvaluator conditionEvaluator;
    private final MarketHoursService marketHoursService;
    private final TelegramNotifierService telegramNotifierService;
    private final QuoteService quoteService;
    private final Clock clock;

    @Value("${stockwash.scheduler.enabled:true}")
    private boolean schedulerEnabled;

    public SmartOrderSchedulerService(SmartOrderRuleRepository smartOrderRuleRepository,
            SmartOrderTriggerLogRepository smartOrderTriggerLogRepository, ConditionEvaluator conditionEvaluator,
            MarketHoursService marketHoursService, TelegramNotifierService telegramNotifierService,
            QuoteService quoteService, Clock clock) {
        this.smartOrderRuleRepository = smartOrderRuleRepository;
        this.smartOrderTriggerLogRepository = smartOrderTriggerLogRepository;
        this.conditionEvaluator = conditionEvaluator;
        this.marketHoursService = marketHoursService;
        this.telegramNotifierService = telegramNotifierService;
        this.quoteService = quoteService;
        this.clock = clock;
    }

    /** 台股 15:00 收盤資料更新完、美股 06:30（台北時間）收盤資料更新完之後都跑一次，確保兩邊的隔日條件都能即時武裝。 */
    @Scheduled(cron = "0 15 15 * * MON-FRI", zone = "Asia/Taipei")
    public void eodEvaluationJobAfterTwClose() {
        eodEvaluationJob();
    }

    @Scheduled(cron = "0 45 6 * * TUE-SAT", zone = "Asia/Taipei")
    public void eodEvaluationJobAfterUsClose() {
        eodEvaluationJob();
    }

    public void eodEvaluationJob() {
        if (!schedulerEnabled) {
            return;
        }
        LocalDate today = today();
        List<SmartOrderRule> rules = smartOrderRuleRepository.findByActiveTrue();
        for (SmartOrderRule rule : rules) {
            try {
                evaluateRuleForEod(rule, today);
            } catch (Exception e) {
                log.error("智慧單 EOD 評估失敗（規則 id={}）：{}", rule.getId(), e.getMessage());
            }
        }
    }

    private void evaluateRuleForEod(SmartOrderRule rule, LocalDate today) {
        List<SmartOrderCondition> eodConditions = SmartOrderConditionCodec.decode(rule.getEodConditionsJson());
        boolean armed = conditionEvaluator.evaluateGroup(eodConditions, rule.getConditionLogic(), rule.getMarket(),
                rule.getCode(), null);

        rule.setNotifiedCountToday(0);
        if (!armed) {
            rule.setArmedDate(null);
            rule.setUpdatedAt(clock.instant());
            smartOrderRuleRepository.save(rule);
            return;
        }

        rule.setArmedDate(today);
        rule.setUpdatedAt(clock.instant());
        smartOrderRuleRepository.save(rule);

        List<SmartOrderCondition> intradayConditions = SmartOrderConditionCodec.decode(rule.getIntradayConditionsJson());
        if (intradayConditions.isEmpty()) {
            tryNotify(rule, "EOD", eodConditions);
        }
    }

    /** 盤中每 30 秒檢查一次，只處理今天已武裝的規則。 */
    @Scheduled(fixedRate = 30000)
    public void intradayCheckJob() {
        if (!schedulerEnabled || !marketHoursService.isAnyMarketOpen()) {
            return;
        }
        LocalDate today = today();
        List<SmartOrderRule> rules = smartOrderRuleRepository.findByActiveTrue();
        for (SmartOrderRule rule : rules) {
            if (!today.equals(rule.getArmedDate())) {
                continue;
            }
            if ("TW".equalsIgnoreCase(rule.getMarket()) && !marketHoursService.isTwMarketOpen()) {
                continue;
            }
            if ("US".equalsIgnoreCase(rule.getMarket()) && !marketHoursService.isUsMarketOpen()) {
                continue;
            }
            try {
                evaluateRuleForIntraday(rule);
            } catch (Exception e) {
                log.error("智慧單盤中評估失敗（規則 id={}）：{}", rule.getId(), e.getMessage());
            }
        }
    }

    private void evaluateRuleForIntraday(SmartOrderRule rule) {
        List<SmartOrderCondition> intradayConditions = SmartOrderConditionCodec.decode(rule.getIntradayConditionsJson());
        if (intradayConditions.isEmpty()) {
            return;
        }
        QuoteView quote = null;
        if (rule.getCode() != null && ConditionEvaluator.needsQuote(intradayConditions)) {
            quote = quoteService.view(rule.getMarket(), rule.getCode());
            if (quote.status() != QuoteStatus.OK) {
                skip(rule, quote.status(), intradayConditions);
                return;
            }
        }
        boolean met = conditionEvaluator.evaluateGroup(intradayConditions, rule.getConditionLogic(), rule.getMarket(),
                rule.getCode(), quote);
        if (met) {
            tryNotify(rule, "INTRADAY", intradayConditions);
        }
    }

    /** 報價不可靠，不判斷也不通知。同一條規則、同一種原因每天只記一筆，不佔通知次數。 */
    private void skip(SmartOrderRule rule, QuoteStatus status, List<SmartOrderCondition> conditions) {
        String reason = switch (status) {
            case STALE -> "報價已過期";
            case MISMATCH -> "報價來源不一致";
            default -> null;
        };
        if (reason == null) {
            log.debug("智慧單規則 id={} 沒有當天的報價（{}），不判斷", rule.getId(), status);
            return;
        }
        Instant startOfDay = today().atStartOfDay(ClockConfig.TAIPEI).toInstant();
        if (smartOrderTriggerLogRepository.existsByRuleIdAndNotifyStatusAndErrorMessageAndTriggeredAtGreaterThanEqual(
                rule.getId(), "SKIPPED", reason, startOfDay)) {
            return;
        }
        Instant now = clock.instant();
        smartOrderTriggerLogRepository.save(new SmartOrderTriggerLog(rule.getId(), now, "INTRADAY",
                SmartOrderConditionCodec.encode(conditions), "SKIPPED", reason, now));
        log.info("智慧單規則「{}」不判斷：{}", rule.getName(), reason);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ClockConfig.TAIPEI);
    }

    private void tryNotify(SmartOrderRule rule, String stage, List<SmartOrderCondition> matchedConditions) {
        if (rule.getNotifiedCountToday() >= rule.getMaxNotificationsPerDay()) {
            return;
        }
        String text = buildMessage(rule, stage, matchedConditions);
        boolean sent = telegramNotifierService.notifyAll(text);
        Instant now = clock.instant();
        rule.setNotifiedCountToday(rule.getNotifiedCountToday() + 1);
        rule.setLastTriggerDate(today());
        rule.setUpdatedAt(now);
        smartOrderRuleRepository.save(rule);

        String snapshot = SmartOrderConditionCodec.encode(matchedConditions);
        smartOrderTriggerLogRepository.save(new SmartOrderTriggerLog(rule.getId(), now, stage, snapshot,
                sent ? "SENT" : "FAILED", sent ? null : "Telegram 傳送失敗或尚未綁定", now));
        log.info("智慧單規則「{}」命中（{} 階段），通知狀態：{}", rule.getName(), stage, sent ? "SENT" : "FAILED");
    }

    private String buildMessage(SmartOrderRule rule, String stage, List<SmartOrderCondition> matchedConditions) {
        StringBuilder sb = new StringBuilder();
        sb.append("[智慧單] ").append(rule.getName()).append(" 條件成立\n");
        String target = "STOCK".equalsIgnoreCase(rule.getScope()) ? rule.getCode() + "（" + rule.getMarket() + "）"
                : rule.getMarket() + " 大盤/總經";
        sb.append("範圍：").append(target).append("\n");
        sb.append("階段：").append("EOD".equals(stage) ? "隔日" : "即時").append("\n");
        for (SmartOrderCondition condition : matchedConditions) {
            sb.append("- ").append(condition.indicatorKey()).append(' ').append(condition.operator()).append(' ')
                    .append(condition.value()).append('\n');
        }
        return sb.toString();
    }
}
