package tw.justin.stockwash.mystrategy;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 每日快照的讀寫（BE3）。後端在美國、資料庫在東京，所以一次讀多天，並記錄讀了多少位元組。
 */
@Repository
public class SnapshotStore {

    /** 保留的交易日數。 */
    public static final int RETENTION_DAYS = 260;

    private static final Logger log = LoggerFactory.getLogger(SnapshotStore.class);

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public SnapshotStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public void save(DailySnapshot snapshot) {
        byte[] payload = snapshot.encode();
        Timestamp now = Timestamp.valueOf(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        jdbc.update("DELETE FROM strategy_snapshot WHERE snapshot_date = ?", snapshot.date());
        jdbc.update("INSERT INTO strategy_snapshot (snapshot_date, format_version, stock_count, payload, created_at) "
                + "VALUES (?, ?, ?, ?, ?)", snapshot.date(), DailySnapshot.FORMAT_VERSION, snapshot.stocks().size(),
                payload, now);
    }

    /** 已有、而且是目前格式版本的快照日期，由舊到新。 */
    public List<LocalDate> currentDates(LocalDate from, LocalDate to) {
        return jdbc.queryForList("SELECT snapshot_date FROM strategy_snapshot WHERE format_version = ? "
                + "AND snapshot_date BETWEEN ? AND ? ORDER BY snapshot_date", LocalDate.class,
                DailySnapshot.FORMAT_VERSION, from, to);
    }

    /** 一次讀一段期間；格式版本不同的不讀。 */
    public List<DailySnapshot> load(LocalDate from, LocalDate to) {
        List<DailySnapshot> snapshots = new ArrayList<>();
        long[] bytes = new long[1];
        jdbc.query("SELECT payload FROM strategy_snapshot WHERE format_version = ? AND snapshot_date BETWEEN ? AND ? "
                + "ORDER BY snapshot_date", rs -> {
                    byte[] payload = rs.getBytes(1);
                    bytes[0] += payload.length;
                    snapshots.add(DailySnapshot.decode(payload));
                }, DailySnapshot.FORMAT_VERSION, from, to);
        log.info("讀取快照 {}～{}：{} 天、{} 位元組", from, to, snapshots.size(), bytes[0]);
        return snapshots;
    }

    /** 不解開，直接取壓縮後的位元組（試算時保留在記憶體約 13 MB，一天一天解開）。由舊到新。 */
    public List<byte[]> loadPayloads(LocalDate from, LocalDate to) {
        List<byte[]> payloads = new ArrayList<>();
        long[] bytes = new long[1];
        jdbc.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement("SELECT payload FROM strategy_snapshot "
                    + "WHERE format_version = ? AND snapshot_date BETWEEN ? AND ? ORDER BY snapshot_date");
            forceBinary(ps);
            ps.setInt(1, DailySnapshot.FORMAT_VERSION);
            ps.setObject(2, from);
            ps.setObject(3, to);
            return ps;
        }, rs -> {
            if (payloads.isEmpty()) {
                lastTransferFormat = transferFormat(rs);
            }
            byte[] payload = rs.getBytes(1);
            bytes[0] += payload.length;
            payloads.add(payload);
        });
        log.info("讀取快照 {}～{}：{} 天、{} 位元組，傳輸格式 {}", from, to, payloads.size(), bytes[0],
                lastTransferFormat);
        return payloads;
    }

    /**
     * PostgreSQL 驅動程式預設要同一個查詢執行 5 次後才用二進位格式，之前 BYTEA 用文字（十六進位）傳，量是兩倍。
     * 門檻設成 -1 讓這個查詢一開始就用二進位。H2 沒有這個設定，略過。
     */
    /** 最近一次 {@link #loadPayloads} 的 BYTEA 傳輸格式：binary、text，不是 PostgreSQL 時是 n/a。給紀錄與測試用。 */
    private volatile String lastTransferFormat = "n/a";

    String lastTransferFormat() {
        return lastTransferFormat;
    }

    private static String transferFormat(java.sql.ResultSet rs) {
        try {
            Class<?> pg = Class.forName("org.postgresql.jdbc.PgResultSet");
            if (!rs.isWrapperFor(pg)) {
                return "n/a";
            }
            java.lang.reflect.Method isBinary = pg.getDeclaredMethod("isBinary", int.class);
            isBinary.setAccessible(true);
            return (boolean) isBinary.invoke(rs.unwrap(pg), 1) ? "binary" : "text";
        } catch (ReflectiveOperationException | java.sql.SQLException | RuntimeException e) {
            return "unknown";
        }
    }

    private static void forceBinary(java.sql.PreparedStatement ps) {
        try {
            Class<?> pg = Class.forName("org.postgresql.PGStatement");
            if (ps.isWrapperFor(pg)) {
                pg.getMethod("setPrepareThreshold", int.class).invoke(ps.unwrap(pg), -1);
            }
        } catch (ReflectiveOperationException | java.sql.SQLException e) {
            log.debug("無法設定二進位傳輸：{}", e.toString());
        }
    }

    /** 最近 count 個目前格式的快照日期，由新到舊。 */
    public List<LocalDate> latestDates(LocalDate upTo, int count) {
        return jdbc.queryForList("SELECT snapshot_date FROM strategy_snapshot WHERE format_version = ? "
                + "AND snapshot_date <= ? ORDER BY snapshot_date DESC LIMIT ?", LocalDate.class,
                DailySnapshot.FORMAT_VERSION, upTo, count);
    }

    /** 只留最近 {@link #RETENTION_DAYS} 個快照。 */
    public int prune() {
        List<LocalDate> dates = jdbc.queryForList(
                "SELECT snapshot_date FROM strategy_snapshot ORDER BY snapshot_date DESC", LocalDate.class);
        if (dates.size() <= RETENTION_DAYS) {
            return 0;
        }
        return jdbc.update("DELETE FROM strategy_snapshot WHERE snapshot_date <= ?", dates.get(RETENTION_DAYS));
    }
}
