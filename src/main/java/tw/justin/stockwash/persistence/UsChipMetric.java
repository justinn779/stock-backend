package tw.justin.stockwash.persistence;

import java.time.Instant;
import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 美股籌碼面：用 SEC Form 4 內部人申報（公開市場買進代碼 P / 賣出代碼 S）彙總出一段期間內的
 * 淨買賣超股數，當作「籌碼面」的替代訊號。美股沒有台股三大法人那種每日公開的官方籌碼資料，
 * 機構 13F 又是季報、延遲揭露，內部人交易是免金鑰資料源裡最接近「即時聰明錢」的替代品。
 */
@Entity
@Table(name = "us_chip_metric")
public class UsChipMetric {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String code;

    @Column(name = "as_of_date", nullable = false)
    private LocalDate asOfDate;

    @Column(name = "window_days", nullable = false)
    private Integer windowDays;

    @Column(name = "insider_buy_shares")
    private Long insiderBuyShares;

    @Column(name = "insider_sell_shares")
    private Long insiderSellShares;

    @Column(name = "insider_net_shares")
    private Long insiderNetShares;

    @Column(name = "insider_buy_count")
    private Integer insiderBuyCount;

    @Column(name = "insider_sell_count")
    private Integer insiderSellCount;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected UsChipMetric() {
        // JPA
    }

    public UsChipMetric(String code, LocalDate asOfDate, Integer windowDays, Long insiderBuyShares,
            Long insiderSellShares, Long insiderNetShares, Integer insiderBuyCount, Integer insiderSellCount,
            Instant fetchedAt) {
        this.code = code;
        this.asOfDate = asOfDate;
        this.windowDays = windowDays;
        this.insiderBuyShares = insiderBuyShares;
        this.insiderSellShares = insiderSellShares;
        this.insiderNetShares = insiderNetShares;
        this.insiderBuyCount = insiderBuyCount;
        this.insiderSellCount = insiderSellCount;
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

    public Integer getWindowDays() {
        return windowDays;
    }

    public Long getInsiderBuyShares() {
        return insiderBuyShares;
    }

    public Long getInsiderSellShares() {
        return insiderSellShares;
    }

    public Long getInsiderNetShares() {
        return insiderNetShares;
    }

    public Integer getInsiderBuyCount() {
        return insiderBuyCount;
    }

    public Integer getInsiderSellCount() {
        return insiderSellCount;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
