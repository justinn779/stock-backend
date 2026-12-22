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
 * 智慧單規則：條件存成 JSON 字串（不正規化成多張表），原型階段條件結構還會演進，JSON 改起來成本最低。
 * eodConditionsJson／intradayConditionsJson 各自是一組 SmartOrderCondition 的 JSON 陣列。
 */
@Entity
@Table(name = "smart_order_rule")
public class SmartOrderRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    /** STOCK or MARKET */
    @Column(nullable = false, length = 10)
    private String scope;

    /** TW or US，scope=MARKET 時也要填，決定要看台股還是美股的大盤資料 */
    @Column(length = 10)
    private String market;

    /** 個股代號，scope=STOCK 時必填 */
    @Column(length = 20)
    private String code;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "eod_conditions_json", columnDefinition = "TEXT")
    private String eodConditionsJson;

    @Column(name = "intraday_conditions_json", columnDefinition = "TEXT")
    private String intradayConditionsJson;

    /** AND or OR，規則內的條件群組怎麼合併 */
    @Column(name = "condition_logic", nullable = false, length = 5)
    private String conditionLogic;

    @Column(name = "max_notifications_per_day", nullable = false)
    private int maxNotificationsPerDay;

    @Column(name = "notified_count_today", nullable = false)
    private int notifiedCountToday;

    @Column(name = "last_trigger_date")
    private LocalDate lastTriggerDate;

    /** 今天隔日條件已經成立（或規則本身沒有隔日條件、預設每天武裝）的日期 */
    @Column(name = "armed_date")
    private LocalDate armedDate;

    /** 收盤判斷用的是哪一個交易日的資料，同一天只判斷一次。最後一次檢查的欄位由 RuleCheckStore 直接讀寫，不在這裡。 */
    @Column(name = "eod_judged_date")
    private LocalDate eodJudgedDate;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SmartOrderRule() {
        // JPA
    }

    public SmartOrderRule(String name, String scope, String market, String code, boolean active,
            String eodConditionsJson, String intradayConditionsJson, String conditionLogic,
            int maxNotificationsPerDay, Instant createdAt) {
        this.name = name;
        this.scope = scope;
        this.market = market;
        this.code = code;
        this.active = active;
        this.eodConditionsJson = eodConditionsJson;
        this.intradayConditionsJson = intradayConditionsJson;
        this.conditionLogic = conditionLogic;
        this.maxNotificationsPerDay = maxNotificationsPerDay;
        this.notifiedCountToday = 0;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public String getMarket() {
        return market;
    }

    public void setMarket(String market) {
        this.market = market;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public String getEodConditionsJson() {
        return eodConditionsJson;
    }

    public void setEodConditionsJson(String eodConditionsJson) {
        this.eodConditionsJson = eodConditionsJson;
    }

    public String getIntradayConditionsJson() {
        return intradayConditionsJson;
    }

    public void setIntradayConditionsJson(String intradayConditionsJson) {
        this.intradayConditionsJson = intradayConditionsJson;
    }

    public String getConditionLogic() {
        return conditionLogic;
    }

    public void setConditionLogic(String conditionLogic) {
        this.conditionLogic = conditionLogic;
    }

    public int getMaxNotificationsPerDay() {
        return maxNotificationsPerDay;
    }

    public void setMaxNotificationsPerDay(int maxNotificationsPerDay) {
        this.maxNotificationsPerDay = maxNotificationsPerDay;
    }

    public int getNotifiedCountToday() {
        return notifiedCountToday;
    }

    public void setNotifiedCountToday(int notifiedCountToday) {
        this.notifiedCountToday = notifiedCountToday;
    }

    public LocalDate getLastTriggerDate() {
        return lastTriggerDate;
    }

    public void setLastTriggerDate(LocalDate lastTriggerDate) {
        this.lastTriggerDate = lastTriggerDate;
    }

    public LocalDate getArmedDate() {
        return armedDate;
    }

    public void setArmedDate(LocalDate armedDate) {
        this.armedDate = armedDate;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public LocalDate getEodJudgedDate() {
        return eodJudgedDate;
    }

    public void setEodJudgedDate(LocalDate eodJudgedDate) {
        this.eodJudgedDate = eodJudgedDate;
    }
}
