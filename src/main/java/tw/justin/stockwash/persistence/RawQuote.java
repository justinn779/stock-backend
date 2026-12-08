package tw.justin.stockwash.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "raw_quotes")
public class RawQuote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String symbol;

    @Column(nullable = false, length = 10)
    private String market;

    @Column(nullable = false, length = 30)
    private String source;

    @Column(precision = 18, scale = 4)
    private BigDecimal price;

    @Column(precision = 18, scale = 4)
    private BigDecimal bid;

    @Column(precision = 18, scale = 4)
    private BigDecimal ask;

    private Long volume;

    @Column(name = "source_ts")
    private Instant sourceTs;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected RawQuote() {
        // JPA
    }

    public RawQuote(String symbol, String market, String source, BigDecimal price, BigDecimal bid,
            BigDecimal ask, Long volume, Instant sourceTs, Instant fetchedAt) {
        this.symbol = symbol;
        this.market = market;
        this.source = source;
        this.price = price;
        this.bid = bid;
        this.ask = ask;
        this.volume = volume;
        this.sourceTs = sourceTs;
        this.fetchedAt = fetchedAt;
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

    public String getSource() {
        return source;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public BigDecimal getBid() {
        return bid;
    }

    public BigDecimal getAsk() {
        return ask;
    }

    public Long getVolume() {
        return volume;
    }

    public Instant getSourceTs() {
        return sourceTs;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
