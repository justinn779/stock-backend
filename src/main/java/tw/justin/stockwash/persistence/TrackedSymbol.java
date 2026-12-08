package tw.justin.stockwash.persistence;

import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 使用者在前端維護的追蹤標的清單：取代寫死在設定檔的 tw-symbols/us-symbols。
 */
@Entity
@Table(name = "tracked_symbol", uniqueConstraints = @UniqueConstraint(columnNames = { "market", "code" }))
public class TrackedSymbol {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String code;

    @Column(nullable = false, length = 10)
    private String market;

    @Column(name = "name_zh", length = 100)
    private String nameZh;

    @Column(name = "name_en", length = 100)
    private String nameEn;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TrackedSymbol() {
        // JPA
    }

    public TrackedSymbol(String code, String market, String nameZh, String nameEn, Instant createdAt) {
        this.code = code;
        this.market = market;
        this.nameZh = nameZh;
        this.nameEn = nameEn;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public String getMarket() {
        return market;
    }

    public String getNameZh() {
        return nameZh;
    }

    public String getNameEn() {
        return nameEn;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
