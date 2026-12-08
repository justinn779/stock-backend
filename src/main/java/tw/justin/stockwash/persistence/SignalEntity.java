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
 * 單一策略對單一標的在某個時間點產出的訊號，對應 signals 表。
 */
@Entity
@Table(name = "signals")
public class SignalEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String symbol;

    @Column(name = "strategy_name", nullable = false, length = 50)
    private String strategyName;

    @Column(name = "signal_type", nullable = false, length = 20)
    private String signalType;

    @Column(precision = 10, scale = 6)
    private BigDecimal score;

    @Column(name = "detail_json", length = 4000)
    private String detailJson;

    @Column(nullable = false)
    private Instant ts;

    protected SignalEntity() {
        // JPA
    }

    public SignalEntity(String symbol, String strategyName, String signalType, BigDecimal score,
            String detailJson, Instant ts) {
        this.symbol = symbol;
        this.strategyName = strategyName;
        this.signalType = signalType;
        this.score = score;
        this.detailJson = detailJson;
        this.ts = ts;
    }

    public Long getId() {
        return id;
    }

    public String getSymbol() {
        return symbol;
    }

    public String getStrategyName() {
        return strategyName;
    }

    public String getSignalType() {
        return signalType;
    }

    public BigDecimal getScore() {
        return score;
    }

    public String getDetailJson() {
        return detailJson;
    }

    public Instant getTs() {
        return ts;
    }
}
