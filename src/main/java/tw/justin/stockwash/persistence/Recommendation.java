package tw.justin.stockwash.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 訊號引擎彙總三層策略後，對單一標的產出的最終建議，對應 recommendations 表。
 */
@Entity
@Table(name = "recommendations")
public class Recommendation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String symbol;

    @Column(nullable = false, length = 20)
    private String action;

    @Column(precision = 5, scale = 4)
    private BigDecimal confidence;

    @Column(name = "rationale_json", length = 4000)
    private String rationaleJson;

    @Column(nullable = false)
    private Instant ts;

    protected Recommendation() {
        // JPA
    }

    public Recommendation(String symbol, String action, BigDecimal confidence, String rationaleJson, Instant ts) {
        this.symbol = symbol;
        this.action = action;
        this.confidence = confidence;
        this.rationaleJson = rationaleJson;
        this.ts = ts;
    }

    public Long getId() {
        return id;
    }

    public String getSymbol() {
        return symbol;
    }

    public String getAction() {
        return action;
    }

    public BigDecimal getConfidence() {
        return confidence;
    }

    public String getRationaleJson() {
        return rationaleJson;
    }

    public Instant getTs() {
        return ts;
    }
}
