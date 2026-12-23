package tw.justin.stockwash.strategy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tw.justin.stockwash.scoring.StrategyParams;

/** 策略版本、啟用紀錄與自動更換開關的讀寫。時間一律存 UTC。 */
@Repository
public class StrategyStore {

    public enum Source {
        INITIAL, AUTO_ADOPT, AUTO_ROLLBACK, MANUAL
    }

    /** changeSummary 是和 basedOn 的差別，v1 兩者都是 null。 */
    public record Version(String version, int number, String basedOn, String changeSummary, StrategyParams params) {
    }

    public record Activation(long id, String version, String previousVersion, Source source, Instant activatedAt) {
    }

    public record Notification(long id, String message) {
    }

    private final JdbcTemplate jdbc;

    public StrategyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 版本 ----

    /** 新到舊。 */
    public List<Version> versions() {
        return jdbc.query("SELECT * FROM strategy_version ORDER BY version_no DESC", StrategyStore::toVersion);
    }

    public Optional<Version> version(String version) {
        return jdbc.query("SELECT * FROM strategy_version WHERE version = ?", StrategyStore::toVersion, version)
                .stream().findFirst();
    }

    /** 要先呼叫 {@link #lockSettings()}，版本號才不會重複。 */
    public Version addVersion(String basedOn, String changeSummary, StrategyParams params, Instant now) {
        int number = versions().get(0).number() + 1;
        Version version = new Version("v" + number, number, basedOn, changeSummary, params);
        jdbc.update("""
                INSERT INTO strategy_version (version, version_no, based_on, change_summary, rsi_weight, macd_weight,
                ma5_weight, technical_weight, entry_threshold, created_at) VALUES (?,?,?,?,?,?,?,?,?,?)""",
                version.version(), number, basedOn, changeSummary, params.rsiWeight(), params.macdWeight(),
                params.ma5Weight(), params.technicalWeight(), params.entryThreshold(), utc(now));
        return version;
    }

    private static Version toVersion(ResultSet rs, int i) throws SQLException {
        return new Version(rs.getString("version"), rs.getInt("version_no"), rs.getString("based_on"),
                StrategyTexts.renameLegacy(rs.getString("change_summary")), toParams(rs, ""));
    }

    static StrategyParams toParams(ResultSet rs, String prefix) throws SQLException {
        return new StrategyParams(rs.getInt(prefix + "rsi_weight"), rs.getInt(prefix + "macd_weight"),
                rs.getInt(prefix + "ma5_weight"), rs.getBigDecimal(prefix + "technical_weight"),
                rs.getBigDecimal(prefix + "entry_threshold"));
    }

    // ---------------------------------------------------------------- 啟用紀錄 ----

    /** 最新的一筆就是目前版本。 */
    public Activation active() {
        return jdbc.query("SELECT * FROM strategy_activation ORDER BY id DESC LIMIT 1", StrategyStore::toActivation)
                .get(0);
    }

    /** 新到舊。 */
    public List<Activation> activations() {
        return jdbc.query("SELECT * FROM strategy_activation ORDER BY id DESC", StrategyStore::toActivation);
    }

    /** @param message 要推播的內容，null 代表不推播 */
    public void activate(String version, String previousVersion, Source source, String message, Instant now) {
        jdbc.update("""
                INSERT INTO strategy_activation (version, previous_version, source, activated_at, notification, message)
                VALUES (?,?,?,?,?,?)""", version, previousVersion, source.name(), utc(now),
                message == null ? "NONE" : "PENDING", message);
    }

    private static Activation toActivation(ResultSet rs, int i) throws SQLException {
        return new Activation(rs.getLong("id"), rs.getString("version"), rs.getString("previous_version"),
                Source.valueOf(rs.getString("source")), instant(rs, "activated_at"));
    }

    // ---------------------------------------------------------------- 開關 ----

    public boolean autoUpdateEnabled() {
        return Boolean.TRUE.equals(
                jdbc.queryForObject("SELECT auto_update_enabled FROM strategy_setting WHERE id = 1", Boolean.class));
    }

    /**
     * 變更版本或開關之前在交易裡呼叫：鎖住設定那一列，其他變更要等這個交易結束。
     *
     * @return 自動更換有沒有開啟
     */
    public boolean lockSettings() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT auto_update_enabled FROM strategy_setting WHERE id = 1 FOR UPDATE", Boolean.class));
    }

    public void setAutoUpdate(boolean enabled) {
        jdbc.update("UPDATE strategy_setting SET auto_update_enabled = ? WHERE id = 1", enabled);
    }

    // ---------------------------------------------------------------- 推播狀態 ----

    /** 還沒送，或明確失敗的通知，舊到新。 */
    public List<Notification> unsentNotifications() {
        return jdbc.query("""
                SELECT id, message FROM strategy_activation WHERE notification IN ('PENDING', 'FAILED')
                ORDER BY id""", (rs, i) -> new Notification(rs.getLong("id"), rs.getString("message")));
    }

    /** 先標記傳送中再送出。中斷時會停在傳送中，無法確定有沒有送達，所以不會重送。 */
    public boolean claimNotification(long id) {
        return jdbc.update("""
                UPDATE strategy_activation SET notification = 'SENDING'
                WHERE id = ? AND notification IN ('PENDING', 'FAILED')""", id) == 1;
    }

    public void setNotification(long id, String status) {
        jdbc.update("UPDATE strategy_activation SET notification = ? WHERE id = ?", status, id);
    }

    // ---------------------------------------------------------------- 轉換 ----

    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
