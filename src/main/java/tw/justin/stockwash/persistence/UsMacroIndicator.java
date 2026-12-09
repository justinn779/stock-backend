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
 * 美股總經指標：領先（OECD 美國綜合領先指標）、同時（Philly Fed 同時經濟活動指數）、
 * 落後（失業率，典型落後指標）。沒有台灣國發會那種官方「景氣對策信號」燈號可用，
 * 單純呈現三項指數數值與月變動。
 */
@Entity
@Table(name = "us_macro_indicator")
public class UsMacroIndicator {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "year_month", nullable = false, length = 10)
    private String yearMonth;

    @Column(name = "leading_index", precision = 14, scale = 4)
    private BigDecimal leadingIndex;

    @Column(name = "coincident_index", precision = 14, scale = 4)
    private BigDecimal coincidentIndex;

    @Column(name = "unemployment_rate", precision = 6, scale = 2)
    private BigDecimal unemploymentRate;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected UsMacroIndicator() {
        // JPA
    }

    public UsMacroIndicator(String yearMonth, BigDecimal leadingIndex, BigDecimal coincidentIndex,
            BigDecimal unemploymentRate, Instant fetchedAt) {
        this.yearMonth = yearMonth;
        this.leadingIndex = leadingIndex;
        this.coincidentIndex = coincidentIndex;
        this.unemploymentRate = unemploymentRate;
        this.fetchedAt = fetchedAt;
    }

    public Long getId() {
        return id;
    }

    public String getYearMonth() {
        return yearMonth;
    }

    public BigDecimal getLeadingIndex() {
        return leadingIndex;
    }

    public BigDecimal getCoincidentIndex() {
        return coincidentIndex;
    }

    public BigDecimal getUnemploymentRate() {
        return unemploymentRate;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
