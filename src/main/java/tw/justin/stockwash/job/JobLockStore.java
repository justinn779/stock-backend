package tw.justin.stockwash.job;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.OptionalLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 背景工作的鎖，每種工作一列。放在資料庫，因為部署時會短暫有兩個實例。
 * 心跳用真實時間，不受 QA 的固定時間影響。
 */
@Repository
public class JobLockStore {

    /** 每日篩選。 */
    public static final int SCREENER = 1;
    /** 每週策略調整。 */
    public static final int TUNING = 2;
    /** 007 我的策略的每日快照。 */
    public static final int SNAPSHOT = 3;

    private final JdbcTemplate jdbc;

    public JobLockStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 沒有人在跑，或上一個工作已經沒有心跳時才拿得到。同時清掉上一個工作的執行編號。 */
    public boolean tryLock(int lock, String owner, Duration staleAfter) {
        Instant now = Instant.now();
        return jdbc.update("""
                UPDATE screener_lock SET owner = ?, run_id = NULL, heartbeat_at = ?
                WHERE id = ? AND (owner IS NULL OR heartbeat_at < ?)""", owner, utc(now), lock,
                utc(now.minus(staleAfter))) == 1;
    }

    /** 公布這次的執行編號，同時觸發的人才不會拿到上一次的。 */
    public void announce(int lock, String owner, long runId) {
        jdbc.update("UPDATE screener_lock SET run_id = ? WHERE id = ? AND owner = ?", runId, lock, owner);
    }

    /** 正在執行的工作的編號。沒有人在跑，或剛拿到鎖還沒公布時是空的。 */
    public OptionalLong runningId(int lock) {
        List<Long> ids = jdbc.queryForList(
                "SELECT run_id FROM screener_lock WHERE id = ? AND owner IS NOT NULL AND run_id IS NOT NULL",
                Long.class, lock);
        return ids.isEmpty() ? OptionalLong.empty() : OptionalLong.of(ids.get(0));
    }

    /** 有人持有鎖，而且還有心跳。 */
    public boolean isHeld(int lock, Duration staleAfter) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM screener_lock WHERE id = ? AND owner IS NOT NULL AND heartbeat_at >= ?",
                Integer.class, lock, utc(Instant.now().minus(staleAfter)));
        return count != null && count > 0;
    }

    /** @return false 代表鎖已經被別人接手，必須停止 */
    public boolean heartbeat(int lock, String owner) {
        return jdbc.update("UPDATE screener_lock SET heartbeat_at = ? WHERE id = ? AND owner = ?", utc(Instant.now()),
                lock, owner) == 1;
    }

    public void unlock(int lock, String owner) {
        jdbc.update("UPDATE screener_lock SET owner = NULL, run_id = NULL, heartbeat_at = NULL WHERE id = ? AND owner = ?",
                lock, owner);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
