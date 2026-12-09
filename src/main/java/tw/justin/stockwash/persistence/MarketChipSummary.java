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
 * 大盤層級籌碼彙總（目前只有台股）：把 ChipIngestionService 當天已經抓到的三大法人買賣超（T86）
 * 與融資融券餘額（MI_MARGN）全市場資料加總，不是只看自選股，給智慧單的「大盤」條件用。
 */
@Entity
@Table(name = "market_chip_summary", uniqueConstraints = @UniqueConstraint(columnNames = { "market", "trade_date" }))
public class MarketChipSummary {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 10)
    private String market;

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

    @Column(name = "margin_balance_total")
    private Long marginBalanceTotal;

    @Column(name = "margin_balance_change_total")
    private Long marginBalanceChangeTotal;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected MarketChipSummary() {
        // JPA
    }

    public MarketChipSummary(String market, LocalDate tradeDate, Long foreignNetShares, Long trustNetShares,
            Long dealerNetShares, Long institutionalNetShares, Long marginBalanceTotal,
            Long marginBalanceChangeTotal, Instant fetchedAt) {
        this.market = market;
        this.tradeDate = tradeDate;
        this.foreignNetShares = foreignNetShares;
        this.trustNetShares = trustNetShares;
        this.dealerNetShares = dealerNetShares;
        this.institutionalNetShares = institutionalNetShares;
        this.marginBalanceTotal = marginBalanceTotal;
        this.marginBalanceChangeTotal = marginBalanceChangeTotal;
        this.fetchedAt = fetchedAt;
    }

    public Long getId() {
        return id;
    }

    public String getMarket() {
        return market;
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

    public Long getMarginBalanceTotal() {
        return marginBalanceTotal;
    }

    public Long getMarginBalanceChangeTotal() {
        return marginBalanceChangeTotal;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
