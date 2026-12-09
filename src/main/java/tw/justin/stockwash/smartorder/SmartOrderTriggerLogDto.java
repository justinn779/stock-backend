package tw.justin.stockwash.smartorder;

import java.time.Instant;
import java.util.List;
import tw.justin.stockwash.persistence.SmartOrderTriggerLog;

public record SmartOrderTriggerLogDto(Long id, Long ruleId, Instant triggeredAt, String stage,
        List<SmartOrderCondition> matchedConditions, String notifyStatus, String errorMessage) {

    public static SmartOrderTriggerLogDto from(SmartOrderTriggerLog log) {
        return new SmartOrderTriggerLogDto(log.getId(), log.getRuleId(), log.getTriggeredAt(), log.getStage(),
                SmartOrderConditionCodec.decode(log.getMatchedConditionsSnapshot()), log.getNotifyStatus(),
                log.getErrorMessage());
    }
}
