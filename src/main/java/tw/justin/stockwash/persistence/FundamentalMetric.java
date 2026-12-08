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
 * 台股個股基本面日快照：本益比/殖利率/股價淨值比（每日）與最新月營收（每月）。
 */
@Entity
@Table(name = "fundamental_metric", uniqueConstraints = @UniqueConstraint(columnNames = { "code", "asOfDate" }))
public class FundamentalMetric {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String code;

    @Column(name = "as_of_date", nullable = false)
    private LocalDate asOfDate;

    @Column(name = "pe_ratio")
    private BigDecimal peRatio;

    @Column(name = "dividend_yield")
    private BigDecimal dividendYield;

    @Column(name = "pb_ratio")
    private BigDecimal pbRatio;

    @Column(name = "revenue_year_month", length = 10)
    private String revenueYearMonth;

    @Column(name = "monthly_revenue")
    private Long monthlyRevenue;

    @Column(name = "revenue_mom_pct")
    private BigDecimal revenueMomPct;

    @Column(name = "revenue_yoy_pct")
    private BigDecimal revenueYoyPct;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected FundamentalMetric() {
        // JPA
    }

    public FundamentalMetric(String code, LocalDate asOfDate, BigDecimal peRatio, BigDecimal dividendYield,
            BigDecimal pbRatio, String revenueYearMonth, Long monthlyRevenue, BigDecimal revenueMomPct,
            BigDecimal revenueYoyPct, Instant fetchedAt) {
        this.code = code;
        this.asOfDate = asOfDate;
        this.peRatio = peRatio;
        this.dividendYield = dividendYield;
        this.pbRatio = pbRatio;
        this.revenueYearMonth = revenueYearMonth;
        this.monthlyRevenue = monthlyRevenue;
        this.revenueMomPct = revenueMomPct;
        this.revenueYoyPct = revenueYoyPct;
        this.fetchedAt = fetchedAt;
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public LocalDate getAsOfDate() {
        return asOfDate;
    }

    public BigDecimal getPeRatio() {
        return peRatio;
    }

    public BigDecimal getDividendYield() {
        return dividendYield;
    }

    public BigDecimal getPbRatio() {
        return pbRatio;
    }

    public String getRevenueYearMonth() {
        return revenueYearMonth;
    }

    public Long getMonthlyRevenue() {
        return monthlyRevenue;
    }

    public BigDecimal getRevenueMomPct() {
        return revenueMomPct;
    }

    public BigDecimal getRevenueYoyPct() {
        return revenueYoyPct;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
