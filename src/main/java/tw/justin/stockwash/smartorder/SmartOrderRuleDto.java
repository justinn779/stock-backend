package tw.justin.stockwash.smartorder;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import tw.justin.stockwash.persistence.SmartOrderRule;

public record SmartOrderRuleDto(Long id, String name, String scope, String market, String code, boolean active,
        List<SmartOrderCondition> eodConditions, List<SmartOrderCondition> intradayConditions, String conditionLogic,
        int maxNotificationsPerDay, int notifiedCountToday, LocalDate lastTriggerDate, LocalDate armedDate,
        Instant createdAt, Instant updatedAt) {

    public static SmartOrderRuleDto from(SmartOrderRule rule) {
        return new SmartOrderRuleDto(rule.getId(), rule.getName(), rule.getScope(), rule.getMarket(), rule.getCode(),
                rule.isActive(), SmartOrderConditionCodec.decode(rule.getEodConditionsJson()),
                SmartOrderConditionCodec.decode(rule.getIntradayConditionsJson()), rule.getConditionLogic(),
                rule.getMaxNotificationsPerDay(), rule.getNotifiedCountToday(), rule.getLastTriggerDate(),
                rule.getArmedDate(), rule.getCreatedAt(), rule.getUpdatedAt());
    }
}
