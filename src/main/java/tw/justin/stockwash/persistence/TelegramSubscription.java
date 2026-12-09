package tw.justin.stockwash.persistence;

import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Telegram 推播綁定狀態。單人原型，正常只會有一筆 active=true 的紀錄。
 */
@Entity
@Table(name = "telegram_subscription")
public class TelegramSubscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "chat_id", nullable = false, length = 50)
    private String chatId;

    @Column(name = "linked_at", nullable = false)
    private Instant linkedAt;

    @Column(nullable = false)
    private boolean active;

    protected TelegramSubscription() {
        // JPA
    }

    public TelegramSubscription(String chatId, Instant linkedAt, boolean active) {
        this.chatId = chatId;
        this.linkedAt = linkedAt;
        this.active = active;
    }

    public Long getId() {
        return id;
    }

    public String getChatId() {
        return chatId;
    }

    public Instant getLinkedAt() {
        return linkedAt;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }
}
