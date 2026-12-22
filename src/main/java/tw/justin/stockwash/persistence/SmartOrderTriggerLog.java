package tw.justin.stockwash.persistence;

import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 智慧單每次命中（或通知失敗）的歷史紀錄，給前端顯示「觸發歷史」用。
 */
@Entity
@Table(name = "smart_order_trigger_log")
public class SmartOrderTriggerLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Column(name = "triggered_at", nullable = false)
    private Instant triggeredAt;

    /** EOD or INTRADAY */
    @Column(nullable = false, length = 10)
    private String stage;

    @Column(name = "matched_conditions_snapshot", columnDefinition = "TEXT")
    private String matchedConditionsSnapshot;

    /** SENT、FAILED，或報價不可靠而沒有判斷的 SKIPPED */
    @Column(name = "notify_status", nullable = false, length = 10)
    private String notifyStatus;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected SmartOrderTriggerLog() {
        // JPA
    }

    public SmartOrderTriggerLog(Long ruleId, Instant triggeredAt, String stage, String matchedConditionsSnapshot,
            String notifyStatus, String errorMessage, Instant createdAt) {
        this.ruleId = ruleId;
        this.triggeredAt = triggeredAt;
        this.stage = stage;
        this.matchedConditionsSnapshot = matchedConditionsSnapshot;
        this.notifyStatus = notifyStatus;
        this.errorMessage = errorMessage;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public Long getRuleId() {
        return ruleId;
    }

    public Instant getTriggeredAt() {
        return triggeredAt;
    }

    public String getStage() {
        return stage;
    }

    public String getMatchedConditionsSnapshot() {
        return matchedConditionsSnapshot;
    }

    public String getNotifyStatus() {
        return notifyStatus;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
