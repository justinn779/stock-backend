package tw.justin.stockwash.smartorder;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 每條規則最後一次檢查。盤中每 30 秒檢查一次，但後端在美國、資料庫在東京，所以放在記憶體，
 * 結果或原因改變時、或距離上次寫入超過 5 分鐘時才寫入。重啟後從資料庫載入。
 */
@Component
public class RuleCheckStore {

    public enum Stage { EOD, INTRADAY }

    public enum Result { MET, NOT_MET, SKIPPED }

    /** 一次檢查。price、quoteTs 只有用到報價的條件才有。 */
    public record Check(Instant checkedAt, Stage stage, Result result, BigDecimal price, Instant quoteTs,
            String skipReason) {

        boolean sameOutcome(Check other) {
            return other != null && stage == other.stage && result == other.result
                    && Objects.equals(skipReason, other.skipReason);
        }
    }

    private record Entry(Check check, Instant writtenAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(RuleCheckStore.class);
    static final Duration WRITE_INTERVAL = Duration.ofMinutes(5);

    private final JdbcTemplate jdbc;
    private final Map<Long, Entry> entries = new ConcurrentHashMap<>();
    private volatile boolean loaded;

    public RuleCheckStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Check get(Long ruleId) {
        ensureLoaded();
        Entry entry = entries.get(ruleId);
        return entry == null ? null : entry.check();
    }

    public void record(Long ruleId, Check check) {
        ensureLoaded();
        Entry before = entries.get(ruleId);
        boolean write = before == null || !check.sameOutcome(before.check())
                || !check.checkedAt().isBefore(before.writtenAt().plus(WRITE_INTERVAL));
        Instant writtenAt = before == null ? Instant.EPOCH : before.writtenAt();
        if (write) {
            try {
                jdbc.update("UPDATE smart_order_rule SET last_checked_at = ?, last_check_stage = ?,"
                        + " last_check_result = ?, last_check_price = ?, last_check_quote_ts = ?, last_skip_reason = ?"
                        + " WHERE id = ?", utc(check.checkedAt()), check.stage().name(), check.result().name(),
                        check.price(), utc(check.quoteTs()), check.skipReason(), ruleId);
                writtenAt = check.checkedAt();
            } catch (RuntimeException e) {
                log.warn("寫入規則 {} 的最後檢查失敗：{}", ruleId, e.getMessage());
            }
        }
        entries.put(ruleId, new Entry(check, writtenAt));
    }

    public void forget(Long ruleId) {
        entries.remove(ruleId);
    }

    /** 測試用：忘掉記憶體，等於重新啟動。 */
    void restart() {
        entries.clear();
        loaded = false;
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (this) {
            if (loaded) {
                return;
            }
            jdbc.query("SELECT id, last_checked_at, last_check_stage, last_check_result, last_check_price,"
                    + " last_check_quote_ts, last_skip_reason FROM smart_order_rule WHERE last_checked_at IS NOT NULL",
                    rs -> {
                        try {
                            Instant checkedAt = instant(rs.getTimestamp("last_checked_at"));
                            Check check = new Check(checkedAt, Stage.valueOf(rs.getString("last_check_stage")),
                                    Result.valueOf(rs.getString("last_check_result")),
                                    rs.getBigDecimal("last_check_price"),
                                    instant(rs.getTimestamp("last_check_quote_ts")), rs.getString("last_skip_reason"));
                            entries.putIfAbsent(rs.getLong("id"), new Entry(check, checkedAt));
                        } catch (IllegalArgumentException | NullPointerException e) {
                            log.warn("規則 {} 的最後檢查無法讀取：{}", rs.getLong("id"), e.getMessage());
                        }
                    });
            loaded = true;
        }
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }
}
