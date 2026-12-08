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
 * 洗價引擎產出的「清洗後報價」：多來源比對後的共識價格 + 來源間差異度。
 */
@Entity
@Table(name = "clean_quotes")
public class CleanQuote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String symbol;

    @Column(nullable = false, length = 10)
    private String market;

    @Column(nullable = false, precision = 18, scale = 4)
    private BigDecimal price;

    @Column(precision = 5, scale = 4)
    private BigDecimal confidence;

    @Column(name = "source_count")
    private Integer sourceCount;

    @Column(name = "max_deviation_pct", precision = 10, scale = 6)
    private BigDecimal maxDeviationPct;

    @Column(nullable = false)
    private Instant ts;

    protected CleanQuote() {
        // JPA
    }

    public CleanQuote(String symbol, String market, BigDecimal price, BigDecimal confidence, Integer sourceCount,
            BigDecimal maxDeviationPct, Instant ts) {
        this.symbol = symbol;
        this.market = market;
        this.price = price;
        this.confidence = confidence;
        this.sourceCount = sourceCount;
        this.maxDeviationPct = maxDeviationPct;
        this.ts = ts;
    }

    public Long getId() {
        return id;
    }

    public String getSymbol() {
        return symbol;
    }

    public String getMarket() {
        return market;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public BigDecimal getConfidence() {
        return confidence;
    }

    public Integer getSourceCount() {
        return sourceCount;
    }

    public BigDecimal getMaxDeviationPct() {
        return maxDeviationPct;
    }

    public Instant getTs() {
        return ts;
    }
}
