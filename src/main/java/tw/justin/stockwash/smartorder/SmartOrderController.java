package tw.justin.stockwash.smartorder;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.persistence.SmartOrderRuleRepository;
import tw.justin.stockwash.persistence.SmartOrderTriggerLogRepository;
import tw.justin.stockwash.persistence.TelegramSubscriptionRepository;
import tw.justin.stockwash.quote.QuoteService;

/**
 * 智慧單規則 CRUD、觸發歷史查詢、指標目錄、Telegram 綁定狀態查詢。
 */
@RestController
@RequestMapping("/api/smart-order")
public class SmartOrderController {

    private static final Set<String> VALID_SCOPES = Set.of("STOCK", "MARKET");
    private static final Set<String> VALID_MARKETS = Set.of("TW", "US");
    private static final Set<String> VALID_LOGIC = Set.of("AND", "OR");

    private final SmartOrderRuleRepository smartOrderRuleRepository;
    private final SmartOrderTriggerLogRepository smartOrderTriggerLogRepository;
    private final TelegramSubscriptionRepository telegramSubscriptionRepository;
    private final TelegramNotifierService telegramNotifierService;
    private final SmartOrderSchedulerService scheduler;
    private final RuleCheckStore checks;
    private final QuoteService quotes;
    private final RuleHistoryBackfill history;

    public SmartOrderController(SmartOrderRuleRepository smartOrderRuleRepository,
            SmartOrderTriggerLogRepository smartOrderTriggerLogRepository,
            TelegramSubscriptionRepository telegramSubscriptionRepository,
            TelegramNotifierService telegramNotifierService, SmartOrderSchedulerService scheduler,
            RuleCheckStore checks, QuoteService quotes, RuleHistoryBackfill history) {
        this.quotes = quotes;
        this.history = history;
        this.scheduler = scheduler;
        this.checks = checks;
        this.smartOrderRuleRepository = smartOrderRuleRepository;
        this.smartOrderTriggerLogRepository = smartOrderTriggerLogRepository;
        this.telegramSubscriptionRepository = telegramSubscriptionRepository;
        this.telegramNotifierService = telegramNotifierService;
    }

    public record IndicatorCatalogEntry(String key, String label, String timing, String scope, String valueType) {
    }

    @GetMapping("/catalog")
    public List<IndicatorCatalogEntry> catalog() {
        return Arrays.stream(IndicatorKey.values())
                .map(k -> new IndicatorCatalogEntry(k.name(), k.label(), k.timing().name(), k.scope().name(),
                        k.valueType().name()))
                .toList();
    }

    @GetMapping("/rules")
    public List<SmartOrderRuleDto> listRules() {
        return smartOrderRuleRepository.findAll().stream().map(this::dto).toList();
    }

    private SmartOrderRuleDto dto(SmartOrderRule rule) {
        return SmartOrderRuleDto.from(rule, scheduler.armedToday(rule), checks.get(rule.getId()));
    }

    public record SaveRuleRequest(String name, String scope, String market, String code, boolean active,
            List<SmartOrderCondition> eodConditions, List<SmartOrderCondition> intradayConditions,
            String conditionLogic, Integer maxNotificationsPerDay) {
    }

    @PostMapping("/rules")
    public ResponseEntity<SmartOrderRuleDto> createRule(@RequestBody SaveRuleRequest request) {
        String error = validate(request);
        if (error != null) {
            return ResponseEntity.badRequest().build();
        }
        SmartOrderRule rule = new SmartOrderRule(request.name().trim(), request.scope().trim().toUpperCase(),
                request.market() == null ? null : request.market().trim().toUpperCase(),
                "STOCK".equalsIgnoreCase(request.scope()) ? request.code().trim().toUpperCase() : null,
                request.active(), SmartOrderConditionCodec.encode(request.eodConditions()),
                SmartOrderConditionCodec.encode(request.intradayConditions()),
                request.conditionLogic().trim().toUpperCase(),
                request.maxNotificationsPerDay() == null ? 1 : request.maxNotificationsPerDay(), Instant.now());
        return ResponseEntity.ok(dto(fetchQuote(smartOrderRuleRepository.save(rule))));
    }

    /** 啟用中的個股規則：立刻在背景抓那一檔的報價，還沒有歷史日線就補（008），都不等它。 */
    private SmartOrderRule fetchQuote(SmartOrderRule rule) {
        if (rule.isActive() && "STOCK".equalsIgnoreCase(rule.getScope()) && rule.getCode() != null) {
            quotes.refreshNew(rule.getMarket(), rule.getCode());
            history.onSaved(rule);
        }
        return rule;
    }

    @PutMapping("/rules/{id}")
    public ResponseEntity<SmartOrderRuleDto> updateRule(@PathVariable Long id,
            @RequestBody SaveRuleRequest request) {
        String error = validate(request);
        if (error != null) {
            return ResponseEntity.badRequest().build();
        }
        return smartOrderRuleRepository.findById(id).map(rule -> {
            rule.setName(request.name().trim());
            rule.setScope(request.scope().trim().toUpperCase());
            rule.setMarket(request.market() == null ? null : request.market().trim().toUpperCase());
            rule.setCode("STOCK".equalsIgnoreCase(request.scope()) ? request.code().trim().toUpperCase() : null);
            rule.setActive(request.active());
            rule.setEodConditionsJson(SmartOrderConditionCodec.encode(request.eodConditions()));
            rule.setIntradayConditionsJson(SmartOrderConditionCodec.encode(request.intradayConditions()));
            rule.setConditionLogic(request.conditionLogic().trim().toUpperCase());
            rule.setMaxNotificationsPerDay(
                    request.maxNotificationsPerDay() == null ? 1 : request.maxNotificationsPerDay());
            rule.setArmedDate(null);
            // 條件可能改了：下一次喚醒或收盤場次用最新的收盤資料重新判斷
            rule.setEodJudgedDate(null);
            rule.setUpdatedAt(Instant.now());
            return ResponseEntity.ok(dto(fetchQuote(smartOrderRuleRepository.save(rule))));
        }).orElse(ResponseEntity.notFound().build());
    }

    @DeleteMapping("/rules/{id}")
    public ResponseEntity<Void> deleteRule(@PathVariable Long id) {
        smartOrderRuleRepository.deleteById(id);
        checks.forget(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/triggers")
    public List<SmartOrderTriggerLogDto> triggers(@RequestParam(required = false) Long ruleId) {
        List<tw.justin.stockwash.persistence.SmartOrderTriggerLog> logs = ruleId == null
                ? smartOrderTriggerLogRepository.findTop50ByOrderByTriggeredAtDesc()
                : smartOrderTriggerLogRepository.findTop50ByRuleIdOrderByTriggeredAtDesc(ruleId);
        return logs.stream().map(SmartOrderTriggerLogDto::from).toList();
    }

    public record TelegramStatusDto(boolean botConfigured, boolean bound, int boundCount) {
    }

    @GetMapping("/telegram/status")
    public TelegramStatusDto telegramStatus() {
        int count = telegramSubscriptionRepository.findByActiveTrue().size();
        return new TelegramStatusDto(telegramNotifierService.isConfigured(), count > 0, count);
    }

    private String validate(SaveRuleRequest request) {
        if (request.name() == null || request.name().isBlank()) {
            return "name required";
        }
        if (request.scope() == null || !VALID_SCOPES.contains(request.scope().trim().toUpperCase())) {
            return "invalid scope";
        }
        boolean isStock = "STOCK".equalsIgnoreCase(request.scope());
        if (request.market() == null || !VALID_MARKETS.contains(request.market().trim().toUpperCase())) {
            return "invalid market";
        }
        if (isStock && (request.code() == null || request.code().isBlank())) {
            return "code required for STOCK scope";
        }
        if (request.conditionLogic() == null || !VALID_LOGIC.contains(request.conditionLogic().trim().toUpperCase())) {
            return "invalid conditionLogic";
        }
        if (request.maxNotificationsPerDay() != null && request.maxNotificationsPerDay() < 1) {
            return "maxNotificationsPerDay must be >= 1";
        }
        return null;
    }
}
