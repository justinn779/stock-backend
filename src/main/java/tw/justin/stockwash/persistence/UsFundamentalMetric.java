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

/**
 * 美股基本面：本益比（用最新收盤價 / TTM EPS 算）與季營收成長率。
 * 資料源是 SEC EDGAR XBRL，季度揭露，沒有台股那種月營收，殖利率也先不做（各公司股利揭露方式不一致，先不硬湊）。
 */
@Entity
@Table(name = "us_fundamental_metric")
public class UsFundamentalMetric {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String code;

    @Column(name = "as_of_date", nullable = false)
    private LocalDate asOfDate;

    @Column(name = "pe_ratio", precision = 12, scale = 4)
    private BigDecimal peRatio;

    @Column(name = "eps_ttm", precision = 12, scale = 4)
    private BigDecimal epsTtm;

    @Column(name = "revenue_period", length = 10)
    private String revenuePeriod;

    @Column(name = "quarterly_revenue")
    private Long quarterlyRevenue;

    @Column(name = "revenue_qoq_pct", precision = 10, scale = 4)
    private BigDecimal revenueQoqPct;

    @Column(name = "revenue_yoy_pct", precision = 10, scale = 4)
    private BigDecimal revenueYoyPct;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected UsFundamentalMetric() {
        // JPA
    }

    public UsFundamentalMetric(String code, LocalDate asOfDate, BigDecimal peRatio, BigDecimal epsTtm,
            String revenuePeriod, Long quarterlyRevenue, BigDecimal revenueQoqPct, BigDecimal revenueYoyPct,
            Instant fetchedAt) {
        this.code = code;
        this.asOfDate = asOfDate;
        this.peRatio = peRatio;
        this.epsTtm = epsTtm;
        this.revenuePeriod = revenuePeriod;
        this.quarterlyRevenue = quarterlyRevenue;
        this.revenueQoqPct = revenueQoqPct;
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

    public BigDecimal getEpsTtm() {
        return epsTtm;
    }

    public String getRevenuePeriod() {
        return revenuePeriod;
    }

    public Long getQuarterlyRevenue() {
        return quarterlyRevenue;
    }

    public BigDecimal getRevenueQoqPct() {
        return revenueQoqPct;
    }

    public BigDecimal getRevenueYoyPct() {
        return revenueYoyPct;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
