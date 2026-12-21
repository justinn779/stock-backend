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
 * 採用過的報價，給 /api/signals/run 讀取歷史。寫入由 {@link tw.justin.stockwash.quote.QuoteStore} 負責。
 * source 是空的是需求 010 以前的平均價，不再採用。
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

    @Column(name = "source_count")
    private Integer sourceCount;

    @Column(name = "max_deviation_pct", precision = 10, scale = 6)
    private BigDecimal maxDeviationPct;

    @Column(length = 20)
    private String source;

    @Column(nullable = false)
    private Instant ts;

    protected CleanQuote() {
        // JPA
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

    public Integer getSourceCount() {
        return sourceCount;
    }

    public BigDecimal getMaxDeviationPct() {
        return maxDeviationPct;
    }

    public String getSource() {
        return source;
    }

    public Instant getTs() {
        return ts;
    }
}
