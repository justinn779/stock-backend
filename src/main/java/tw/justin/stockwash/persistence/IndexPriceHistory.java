package tw.justin.stockwash.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 大盤指數每日收盤（目前只有台股加權指數 TAIEX）。資料源只提供收盤值，沒有開高低。
 */
@Entity
@Table(name = "index_price_history", uniqueConstraints = @UniqueConstraint(columnNames = { "index_code", "trade_date" }))
public class IndexPriceHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "index_code", nullable = false, length = 20)
    private String indexCode;

    @Column(name = "trade_date", nullable = false)
    private LocalDate tradeDate;

    @Column(name = "close_price", nullable = false, precision = 18, scale = 4)
    private BigDecimal closePrice;

    @Column(name = "change_points", precision = 18, scale = 4)
    private BigDecimal changePoints;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected IndexPriceHistory() {
        // JPA
    }

    public IndexPriceHistory(String indexCode, LocalDate tradeDate, BigDecimal closePrice, BigDecimal changePoints,
            Instant fetchedAt) {
        this.indexCode = indexCode;
        this.tradeDate = tradeDate;
        this.closePrice = closePrice;
        this.changePoints = changePoints;
        this.fetchedAt = fetchedAt;
    }

    public Long getId() {
        return id;
    }

    public String getIndexCode() {
        return indexCode;
    }

    public LocalDate getTradeDate() {
        return tradeDate;
    }

    public BigDecimal getClosePrice() {
        return closePrice;
    }

    public BigDecimal getChangePoints() {
        return changePoints;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
