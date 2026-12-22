package tw.justin.stockwash.smartorder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.smartorder.RuleCheckStore.Check;

/** v5 新增 armedToday、lastCheck。 */
public record SmartOrderRuleDto(Long id, String name, String scope, String market, String code, boolean active,
        List<SmartOrderCondition> eodConditions, List<SmartOrderCondition> intradayConditions, String conditionLogic,
        int maxNotificationsPerDay, int notifiedCountToday, LocalDate lastTriggerDate, LocalDate armedDate,
        Instant createdAt, Instant updatedAt, boolean armedToday, LastCheckDto lastCheck) {

    /** 最後一次判斷。時間用台北時間。 */
    public record LastCheckDto(OffsetDateTime checkedAt, String stage, String result, BigDecimal price,
            OffsetDateTime quoteTs, String skipReason) {

        static LastCheckDto from(Check check) {
            return check == null ? null : new LastCheckDto(taipei(check.checkedAt()), check.stage().name(),
                    check.result().name(), check.price(), taipei(check.quoteTs()), check.skipReason());
        }

        private static OffsetDateTime taipei(Instant instant) {
            return instant == null ? null : instant.atZone(ClockConfig.TAIPEI).toOffsetDateTime();
        }
    }

    public static SmartOrderRuleDto from(SmartOrderRule rule, boolean armedToday, Check lastCheck) {
        return new SmartOrderRuleDto(rule.getId(), rule.getName(), rule.getScope(), rule.getMarket(), rule.getCode(),
                rule.isActive(), SmartOrderConditionCodec.decode(rule.getEodConditionsJson()),
                SmartOrderConditionCodec.decode(rule.getIntradayConditionsJson()), rule.getConditionLogic(),
                rule.getMaxNotificationsPerDay(), rule.getNotifiedCountToday(), rule.getLastTriggerDate(),
                rule.getArmedDate(), rule.getCreatedAt(), rule.getUpdatedAt(), armedToday, LastCheckDto.from(lastCheck));
    }
}
