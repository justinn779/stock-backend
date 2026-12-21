package tw.justin.stockwash.screener;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 每日篩選的執行紀錄。 */
@Repository
public class ScreenerRunStore {

    public enum Status {
        RUNNING, COMPLETED, NON_TRADING_DAY, WAITING_SOURCE, EXPIRED, FAILED
    }

    public record Run(long id, LocalDate dataDate, Status status, String step, String failedSource, Instant startedAt,
            Instant finishedAt) {
    }

    private final JdbcTemplate jdbc;

    public ScreenerRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 拿到鎖之後才呼叫：這時還是 RUNNING 的紀錄都是中斷的。已經發布清單的算完成。 */
    public void closeInterrupted(Instant now) {
        jdbc.update("""
                UPDATE screener_run SET finished_at = ?, step = 'INTERRUPTED',
                status = CASE WHEN EXISTS (SELECT 1 FROM screener_day d WHERE d.run_id = screener_run.id)
                THEN 'COMPLETED' ELSE 'FAILED' END WHERE status = 'RUNNING'""", ScreenerStore.utc(now));
    }

    public Run create(LocalDate dataDate, Instant now) {
        jdbc.update("INSERT INTO screener_run (data_date, status, step, started_at) VALUES (?, 'RUNNING', 'STARTING', ?)",
                dataDate, ScreenerStore.utc(now));
        return latest().orElseThrow(); // 持有鎖的時候才會新增，所以最新的就是這一筆
    }

    public void step(long id, String step) {
        jdbc.update("UPDATE screener_run SET step = ? WHERE id = ?", step, id);
    }

    public void finish(long id, Status status, String failedSource, String detail, Instant now) {
        String shortened = detail == null || detail.length() <= 500 ? detail : detail.substring(0, 500);
        jdbc.update("""
                UPDATE screener_run SET status = ?, failed_source = ?, error_detail = ?, finished_at = ?
                WHERE id = ? AND status = 'RUNNING'""", status.name(), failedSource, shortened,
                ScreenerStore.utc(now), id);
    }

    public Optional<Run> find(long id) {
        return jdbc.query("SELECT * FROM screener_run WHERE id = ?", ScreenerRunStore::toRun, id).stream().findFirst();
    }

    public Optional<Run> latest() {
        return jdbc.query("SELECT * FROM screener_run ORDER BY id DESC LIMIT 1", ScreenerRunStore::toRun).stream()
                .findFirst();
    }

    public Optional<Run> latest(LocalDate dataDate) {
        return jdbc.query("SELECT * FROM screener_run WHERE data_date = ? ORDER BY id DESC LIMIT 1",
                ScreenerRunStore::toRun, dataDate).stream().findFirst();
    }

    public void purgeBefore(LocalDate dataDate) {
        jdbc.update("DELETE FROM screener_run WHERE data_date < ?", dataDate);
    }

    private static Run toRun(ResultSet rs, int i) throws SQLException {
        return new Run(rs.getLong("id"), rs.getObject("data_date", LocalDate.class),
                Status.valueOf(rs.getString("status")), rs.getString("step"), rs.getString("failed_source"),
                ScreenerStore.instant(rs, "started_at"), ScreenerStore.instant(rs, "finished_at"));
    }
}
