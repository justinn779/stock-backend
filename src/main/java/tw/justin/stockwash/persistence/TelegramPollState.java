package tw.justin.stockwash.persistence;

import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 記錄輪詢 Telegram getUpdates 已經處理到哪個 update_id，避免重複處理同一則 /start 訊息。
 * 固定只有一筆（id=1），由 V15 migration 預先插入。
 */
@Entity
@Table(name = "telegram_poll_state")
public class TelegramPollState {

    @Id
    private Long id;

    @Column(name = "last_update_id", nullable = false)
    private long lastUpdateId;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TelegramPollState() {
        // JPA
    }

    public TelegramPollState(Long id, long lastUpdateId, Instant updatedAt) {
        this.id = id;
        this.lastUpdateId = lastUpdateId;
        this.updatedAt = updatedAt;
    }

    public Long getId() {
        return id;
    }

    public long getLastUpdateId() {
        return lastUpdateId;
    }

    public void setLastUpdateId(long lastUpdateId) {
        this.lastUpdateId = lastUpdateId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
