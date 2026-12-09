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
 * 台灣總經月資料：國發會景氣指標與景氣對策信號（燈號）。全市場共用一份，不綁定個股。
 */
@Entity
@Table(name = "macro_indicator")
public class MacroIndicator {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "year_month", nullable = false, unique = true, length = 10)
    private String yearMonth;

    @Column(name = "leading_index")
    private BigDecimal leadingIndex;

    @Column(name = "coincident_index")
    private BigDecimal coincidentIndex;

    @Column(name = "lagging_index")
    private BigDecimal laggingIndex;

    @Column(name = "signal_score")
    private Integer signalScore;

    @Column(name = "signal_light", length = 10)
    private String signalLight;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected MacroIndicator() {
        // JPA
    }

    public MacroIndicator(String yearMonth, BigDecimal leadingIndex, BigDecimal coincidentIndex,
            BigDecimal laggingIndex, Integer signalScore, String signalLight, Instant fetchedAt) {
        this.yearMonth = yearMonth;
        this.leadingIndex = leadingIndex;
        this.coincidentIndex = coincidentIndex;
        this.laggingIndex = laggingIndex;
        this.signalScore = signalScore;
        this.signalLight = signalLight;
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

    public BigDecimal getLaggingIndex() {
        return laggingIndex;
    }

    public Integer getSignalScore() {
        return signalScore;
    }

    public String getSignalLight() {
        return signalLight;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
