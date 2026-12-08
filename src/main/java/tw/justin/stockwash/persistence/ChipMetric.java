package tw.justin.stockwash.persistence;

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
 * 台股個股籌碼面日資料：三大法人買賣超股數、融資融券餘額變化。
 */
@Entity
@Table(name = "chip_metric", uniqueConstraints = @UniqueConstraint(columnNames = { "code", "tradeDate" }))
public class ChipMetric {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String code;

    @Column(name = "trade_date", nullable = false)
    private LocalDate tradeDate;

    @Column(name = "foreign_net_shares")
    private Long foreignNetShares;

    @Column(name = "trust_net_shares")
    private Long trustNetShares;

    @Column(name = "dealer_net_shares")
    private Long dealerNetShares;

    @Column(name = "institutional_net_shares")
    private Long institutionalNetShares;

    @Column(name = "margin_balance")
    private Long marginBalance;

    @Column(name = "margin_balance_change")
    private Long marginBalanceChange;

    @Column(name = "short_balance")
    private Long shortBalance;

    @Column(name = "short_balance_change")
    private Long shortBalanceChange;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected ChipMetric() {
        // JPA
    }

    public ChipMetric(String code, LocalDate tradeDate, Long foreignNetShares, Long trustNetShares,
            Long dealerNetShares, Long institutionalNetShares, Long marginBalance, Long marginBalanceChange,
            Long shortBalance, Long shortBalanceChange, Instant fetchedAt) {
        this.code = code;
        this.tradeDate = tradeDate;
        this.foreignNetShares = foreignNetShares;
        this.trustNetShares = trustNetShares;
        this.dealerNetShares = dealerNetShares;
        this.institutionalNetShares = institutionalNetShares;
        this.marginBalance = marginBalance;
        this.marginBalanceChange = marginBalanceChange;
        this.shortBalance = shortBalance;
        this.shortBalanceChange = shortBalanceChange;
        this.fetchedAt = fetchedAt;
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public LocalDate getTradeDate() {
        return tradeDate;
    }

    public Long getForeignNetShares() {
        return foreignNetShares;
    }

    public Long getTrustNetShares() {
        return trustNetShares;
    }

    public Long getDealerNetShares() {
        return dealerNetShares;
    }

    public Long getInstitutionalNetShares() {
        return institutionalNetShares;
    }

    public Long getMarginBalance() {
        return marginBalance;
    }

    public Long getMarginBalanceChange() {
        return marginBalanceChange;
    }

    public Long getShortBalance() {
        return shortBalance;
    }

    public Long getShortBalanceChange() {
        return shortBalanceChange;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
