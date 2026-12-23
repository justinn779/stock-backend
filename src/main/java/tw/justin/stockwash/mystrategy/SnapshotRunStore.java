package tw.justin.stockwash.mystrategy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 更新試算資料的執行紀錄。 */
@Repository
public class SnapshotRunStore {

    public enum Status {
        RUNNING, COMPLETED, INTERRUPTED, FAILED
    }

    public record Run(long id, LocalDate dataDate, Status status, String step, String message, Instant startedAt,
            Instant finishedAt) {
    }

    private final JdbcTemplate jdbc;

    public SnapshotRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Run create(LocalDate dataDate, Status status, String step, String message, Instant now) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement("INSERT INTO strategy_snapshot_run (data_date, status, step, message, "
                    + "started_at, finished_at) VALUES (?, ?, ?, ?, ?, ?)", new String[] { "id" });
            ps.setObject(1, dataDate);
            ps.setString(2, status.name());
            ps.setString(3, step);
            ps.setString(4, message);
            ps.setTimestamp(5, utc(now));
            ps.setTimestamp(6, status == Status.RUNNING ? null : utc(now));
            return ps;
        }, keys);
        return find(keys.getKey().longValue()).orElseThrow();
    }

    public void step(long id, String step) {
        jdbc.update("UPDATE strategy_snapshot_run SET step = ? WHERE id = ?", step, id);
    }

    public void finish(long id, Status status, String message, Instant now) {
        jdbc.update("UPDATE strategy_snapshot_run SET status = ?, message = ?, finished_at = ? WHERE id = ?",
                status.name(), message == null ? null : message.substring(0, Math.min(500, message.length())),
                utc(now), id);
    }

    /** 服務重啟前沒有結束的，改成中斷。 */
    public void closeInterrupted(Instant now) {
        jdbc.update("UPDATE strategy_snapshot_run SET status = 'INTERRUPTED', message = '服務重新啟動', "
                + "finished_at = ? WHERE status = 'RUNNING'", utc(now));
    }

    public Optional<Run> find(long id) {
        return jdbc.query("SELECT id, data_date, status, step, message, started_at, finished_at "
                + "FROM strategy_snapshot_run WHERE id = ?", SnapshotRunStore::row, id).stream().findFirst();
    }

    private static Run row(ResultSet rs, int i) throws SQLException {
        Timestamp finished = rs.getTimestamp(7);
        return new Run(rs.getLong(1), rs.getObject(2, LocalDate.class), Status.valueOf(rs.getString(3)),
                rs.getString(4), rs.getString(5), rs.getTimestamp(6).toLocalDateTime().toInstant(ZoneOffset.UTC),
                finished == null ? null : finished.toLocalDateTime().toInstant(ZoneOffset.UTC));
    }

    private static Timestamp utc(Instant instant) {
        return Timestamp.valueOf(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
    }
}
