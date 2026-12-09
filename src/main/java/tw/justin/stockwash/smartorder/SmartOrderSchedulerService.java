package tw.justin.stockwash.smartorder;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.persistence.SmartOrderRuleRepository;
import tw.justin.stockwash.persistence.SmartOrderTriggerLog;
import tw.justin.stockwash.persistence.SmartOrderTriggerLogRepository;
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
    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");

    private final SmartOrderRuleRepository smartOrderRuleRepository;
    private final SmartOrderTriggerLogRepository smartOrderTriggerLogRepository;
    private final ConditionEvaluator conditionEvaluator;
    private final MarketHoursService marketHoursService;
    private final TelegramNotifierService telegramNotifierService;

    @Value("${stockwash.scheduler.enabled:true}")
    private boolean schedulerEnabled;

    public SmartOrderSchedulerService(SmartOrderRuleRepository smartOrderRuleRepository,
            SmartOrderTriggerLogRepository smartOrderTriggerLogRepository, ConditionEvaluator conditionEvaluator,
            MarketHoursService marketHoursService, TelegramNotifierService telegramNotifierService) {
        this.smartOrderRuleRepository = smartOrderRuleRepository;
        this.smartOrderTriggerLogRepository = smartOrderTriggerLogRepository;
        this.conditionEvaluator = conditionEvaluator;
        this.marketHoursService = marketHoursService;
        this.telegramNotifierService = telegramNotifierService;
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
        LocalDate today = LocalDate.now(TAIPEI);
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
                rule.getCode());

        rule.setNotifiedCountToday(0);
        if (!armed) {
            rule.setArmedDate(null);
            rule.setUpdatedAt(Instant.now());
            smartOrderRuleRepository.save(rule);
            return;
        }

        rule.setArmedDate(today);
        rule.setUpdatedAt(Instant.now());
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
        LocalDate today = LocalDate.now(TAIPEI);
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
        boolean met = conditionEvaluator.evaluateGroup(intradayConditions, rule.getConditionLogic(), rule.getMarket(),
                rule.getCode());
        if (met) {
            tryNotify(rule, "INTRADAY", intradayConditions);
        }
    }

    private void tryNotify(SmartOrderRule rule, String stage, List<SmartOrderCondition> matchedConditions) {
        if (rule.getNotifiedCountToday() >= rule.getMaxNotificationsPerDay()) {
            return;
        }
        String text = buildMessage(rule, stage, matchedConditions);
        boolean sent = telegramNotifierService.notifyAll(text);
        Instant now = Instant.now();
        rule.setNotifiedCountToday(rule.getNotifiedCountToday() + 1);
        rule.setLastTriggerDate(LocalDate.now(TAIPEI));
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
