package tw.justin.stockwash.screener;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.scoring.DimensionScore;

/** 篩選清單、預測、結果、對照組的讀寫。時間一律存 UTC。 */
@Repository
public class ScreenerStore {

    public record Day(LocalDate dataDate, String strategyVersion, int scannedTwse, int scannedTpex, int eligibleCount,
            Instant completedAt, String notification) {
    }

    /** outcome 為 null 代表等待結果；outcomeDate 是判斷結果的交易日。 */
    public record Prediction(long id, LocalDate dataDate, Direction direction, int rank, String code, String name,
            Exchange exchange, String strategyVersion, BigDecimal signalClose, BigDecimal shortScore,
            BigDecimal midScore, List<DimensionScore> dimensions, BigDecimal expectedMovePct,
            OutcomeJudge.Outcome outcome, LocalDate outcomeDate) {

        public String status() {
            return outcome == null ? "PENDING" : outcome.status().name();
        }
    }

    public record Control(LocalDate dataDate, Direction direction, String strategyVersion, LocalDate outcomeDate,
            int controlSample, int controlHit, int selectedSample, int selectedHit) {
    }

    /** 一檔股票在某個資料日的資格判斷資料。 */
    public record Liquidity(String code, String name, Exchange exchange, int historyDays, long turnover,
            BigDecimal close, long closeTurnover) {
    }

    private static final String PREDICTION_SELECT = """
            SELECT p.*, o.status, o.undetermined_reason, o.outcome_date, o.open_price, o.target_price, o.stop_price,
            o.high_price, o.low_price, o.close_price, o.target_hit_at, o.stop_hit_at, o.open_to_close_pct
            FROM screener_prediction p LEFT JOIN screener_outcome o ON o.prediction_id = p.id""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ScreenerStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 選股資料 ----

    /** 資料日當天有收盤價的所有普通股。turnover 是 turnoverFrom 到資料日的成交金額合計，停牌日自然是 0。 */
    public List<Liquidity> liquidity(LocalDate dataDate, LocalDate turnoverFrom) {
        return jdbc.query("""
                SELECT l.code, l.name, l.exchange, s.days, s.turnover, d.close_price, d.turnover AS close_turnover
                FROM stock_listing l
                JOIN price_history d ON d.code = l.code AND d.trade_date = ?
                JOIN (SELECT code, COUNT(*) AS days,
                        SUM(CASE WHEN trade_date >= ? THEN COALESCE(turnover, 0) ELSE 0 END) AS turnover
                      FROM price_history WHERE trade_date <= ? GROUP BY code) s ON s.code = l.code
                ORDER BY l.code""",
                (rs, i) -> new Liquidity(rs.getString("code"), rs.getString("name"),
                        Exchange.valueOf(rs.getString("exchange")), rs.getInt("days"), rs.getLong("turnover"),
                        rs.getBigDecimal("close_price"), rs.getLong("close_turnover")),
                dataDate, turnoverFrom, dataDate);
    }

    // ---------------------------------------------------------------- 清單與預測 ----

    /** 要在交易裡呼叫：清單和預測必須同時出現。 */
    public void publish(Day day, long runId, List<SignalSelector.Candidate> longs,
            List<SignalSelector.Candidate> shorts) {
        jdbc.update("""
                INSERT INTO screener_day (data_date, run_id, strategy_version, scanned_twse, scanned_tpex,
                eligible_count, completed_at, notification) VALUES (?,?,?,?,?,?,?,?)""", day.dataDate(), runId,
                day.strategyVersion(), day.scannedTwse(), day.scannedTpex(), day.eligibleCount(),
                utc(day.completedAt()), day.notification());
        insertPredictions(day, Direction.LONG, longs);
        insertPredictions(day, Direction.SHORT, shorts);
    }

    private void insertPredictions(Day day, Direction direction, List<SignalSelector.Candidate> selected) {
        int rank = 1;
        for (SignalSelector.Candidate c : selected) {
            jdbc.update("""
                    INSERT INTO screener_prediction (data_date, direction, rank_no, code, name, exchange,
                    strategy_version, signal_close, short_score, mid_score, dimensions_json, expected_move_pct)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?)""", day.dataDate(), direction.name(), rank++, c.code(), c.name(),
                    c.exchange().name(), day.strategyVersion(), c.close(), c.shortScore(), c.midScore(),
                    toJson(c.dimensions()), c.expectedMovePct());
        }
    }

    public Optional<Day> day(LocalDate dataDate) {
        return jdbc.query("SELECT * FROM screener_day WHERE data_date = ?", ScreenerStore::toDay, dataDate).stream()
                .findFirst();
    }

    public Optional<Day> latestDay() {
        return jdbc.query("SELECT * FROM screener_day ORDER BY data_date DESC LIMIT 1", ScreenerStore::toDay).stream()
                .findFirst();
    }

    public Optional<Day> previousDay(LocalDate before) {
        return jdbc.query("SELECT * FROM screener_day WHERE data_date < ? ORDER BY data_date DESC LIMIT 1",
                ScreenerStore::toDay, before).stream().findFirst();
    }

    /** 還沒有對照組統計的清單，舊到新。 */
    public List<Day> daysWithoutControl() {
        return jdbc.query("""
                SELECT * FROM screener_day d WHERE NOT EXISTS
                (SELECT 1 FROM screener_control c WHERE c.data_date = d.data_date) ORDER BY data_date""",
                ScreenerStore::toDay);
    }

    private static Day toDay(ResultSet rs, int i) throws SQLException {
        return new Day(rs.getObject("data_date", LocalDate.class), rs.getString("strategy_version"),
                rs.getInt("scanned_twse"), rs.getInt("scanned_tpex"), rs.getInt("eligible_count"),
                instant(rs, "completed_at"), rs.getString("notification"));
    }

    public List<Prediction> predictions(LocalDate dataDate) {
        return jdbc.query(PREDICTION_SELECT + " WHERE p.data_date = ? ORDER BY p.direction, p.rank_no",
                this::toPrediction, dataDate);
    }

    public List<Prediction> pendingPredictions() {
        return jdbc.query(PREDICTION_SELECT
                + " WHERE o.prediction_id IS NULL ORDER BY p.data_date, p.direction, p.rank_no", this::toPrediction);
    }

    /** direction、strategyVersion 為 null 代表不篩選。 */
    public List<Prediction> predictionPage(Direction direction, String strategyVersion, int page, int size) {
        String name = direction == null ? null : direction.name();
        return jdbc.query(PREDICTION_SELECT + filter("p")
                + " ORDER BY p.data_date DESC, p.direction, p.rank_no LIMIT ? OFFSET ?", this::toPrediction, name, name,
                strategyVersion, strategyVersion, size, (long) page * size);
    }

    public long countPredictions(Direction direction, String strategyVersion) {
        String name = direction == null ? null : direction.name();
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM screener_prediction p" + filter("p"), Long.class, name,
                name, strategyVersion, strategyVersion);
        return count == null ? 0 : count;
    }

    /** 參數可能是 null，PostgreSQL 需要 CAST 才知道型別。 */
    private static String filter(String alias) {
        return " WHERE (CAST(? AS VARCHAR) IS NULL OR " + alias + ".direction = ?)"
                + " AND (CAST(? AS VARCHAR) IS NULL OR " + alias + ".strategy_version = ?)";
    }

    private Prediction toPrediction(ResultSet rs, int i) throws SQLException {
        String status = rs.getString("status");
        OutcomeJudge.Outcome outcome = null;
        if (status != null) {
            BigDecimal open = rs.getBigDecimal("open_price");
            String reason = rs.getString("undetermined_reason");
            outcome = new OutcomeJudge.Outcome(OutcomeJudge.Status.valueOf(status),
                    reason == null ? null : OutcomeJudge.Reason.valueOf(reason),
                    open == null ? null : new OutcomeJudge.DailyBar(open, rs.getBigDecimal("high_price"),
                            rs.getBigDecimal("low_price"), rs.getBigDecimal("close_price")),
                    rs.getBigDecimal("target_price"), rs.getBigDecimal("stop_price"),
                    time(rs.getString("target_hit_at")), time(rs.getString("stop_hit_at")),
                    rs.getBigDecimal("open_to_close_pct"));
        }
        return new Prediction(rs.getLong("id"), rs.getObject("data_date", LocalDate.class),
                Direction.valueOf(rs.getString("direction")), rs.getInt("rank_no"), rs.getString("code"),
                rs.getString("name"), Exchange.valueOf(rs.getString("exchange")), rs.getString("strategy_version"),
                rs.getBigDecimal("signal_close"), rs.getBigDecimal("short_score"), rs.getBigDecimal("mid_score"),
                fromJson(rs.getString("dimensions_json")), rs.getBigDecimal("expected_move_pct"), outcome,
                rs.getObject("outcome_date", LocalDate.class));
    }

    // ---------------------------------------------------------------- 結果與對照組 ----

    public void saveOutcome(long predictionId, LocalDate outcomeDate, OutcomeJudge.Outcome outcome) {
        OutcomeJudge.DailyBar bar = outcome.bar();
        jdbc.update("""
                INSERT INTO screener_outcome (prediction_id, status, undetermined_reason, outcome_date, open_price,
                target_price, stop_price, high_price, low_price, close_price, target_hit_at, stop_hit_at,
                open_to_close_pct, decided_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)""", predictionId,
                outcome.status().name(), outcome.reason() == null ? null : outcome.reason().name(), outcomeDate,
                bar == null ? null : bar.open(), outcome.target(), outcome.stop(), bar == null ? null : bar.high(),
                bar == null ? null : bar.low(), bar == null ? null : bar.close(), text(outcome.targetHitAt()),
                text(outcome.stopHitAt()), outcome.openToClosePct(), utc(Instant.now()));
    }

    public void saveControl(Control c) {
        jdbc.update("""
                INSERT INTO screener_control (data_date, direction, strategy_version, outcome_date, control_sample,
                control_hit, selected_sample, selected_hit) VALUES (?,?,?,?,?,?,?,?)""", c.dataDate(),
                c.direction().name(), c.strategyVersion(), c.outcomeDate(), c.controlSample(), c.controlHit(),
                c.selectedSample(), c.selectedHit());
    }

    public List<Control> controls(Direction direction, String strategyVersion) {
        String name = direction == null ? null : direction.name();
        return jdbc.query("SELECT * FROM screener_control c" + filter("c"), (rs, i) -> new Control(
                rs.getObject("data_date", LocalDate.class), Direction.valueOf(rs.getString("direction")),
                rs.getString("strategy_version"), rs.getObject("outcome_date", LocalDate.class),
                rs.getInt("control_sample"), rs.getInt("control_hit"), rs.getInt("selected_sample"),
                rs.getInt("selected_hit")), name, name, strategyVersion, strategyVersion);
    }

    public List<Day> allDays() {
        return jdbc.query("SELECT * FROM screener_day ORDER BY data_date DESC", ScreenerStore::toDay);
    }

    /** 累計成效只需要這幾欄，不讀取理由等較大的欄位。 */
    public record OutcomeRow(LocalDate dataDate, Direction direction, String status, LocalDate outcomeDate,
            BigDecimal openToClosePct) {
    }

    public List<OutcomeRow> outcomeRows(Direction direction, String strategyVersion) {
        String name = direction == null ? null : direction.name();
        return jdbc.query("""
                SELECT p.data_date, p.direction, o.status, o.outcome_date, o.open_to_close_pct
                FROM screener_prediction p LEFT JOIN screener_outcome o ON o.prediction_id = p.id""" + filter("p"),
                (rs, i) -> new OutcomeRow(rs.getObject("data_date", LocalDate.class),
                        Direction.valueOf(rs.getString("direction")),
                        rs.getString("status") == null ? "PENDING" : rs.getString("status"),
                        rs.getObject("outcome_date", LocalDate.class), rs.getBigDecimal("open_to_close_pct")),
                name, name, strategyVersion, strategyVersion);
    }

    // ---------------------------------------------------------------- 推播狀態 ----

    /** 先標記傳送中再送出，只有標記成功的人可以送。 */
    public boolean claimNotification(LocalDate dataDate) {
        return jdbc.update("""
                UPDATE screener_day SET notification = 'SENDING'
                WHERE data_date = ? AND notification IN ('PENDING', 'FAILED')""", dataDate) == 1;
    }

    public void setNotification(LocalDate dataDate, String status) {
        jdbc.update("UPDATE screener_day SET notification = ? WHERE data_date = ?", status, dataDate);
    }

    /** 上一個工作在傳送途中中斷，無法確定有沒有送達，所以不重送。 */
    public void abandonInterruptedNotifications() {
        jdbc.update("UPDATE screener_day SET notification = 'UNCERTAIN' WHERE notification = 'SENDING'");
    }

    // ---------------------------------------------------------------- 資料庫大小 ----

    /** 只有 PostgreSQL 查得到，本機的 H2 回傳空值。 */
    public Optional<Long> databaseBytes() {
        Boolean postgres = jdbc.execute(
                (java.sql.Connection c) -> c.getMetaData().getDatabaseProductName().equals("PostgreSQL"));
        return Boolean.TRUE.equals(postgres)
                ? Optional.ofNullable(jdbc.queryForObject("SELECT pg_database_size(current_database())", Long.class))
                : Optional.empty();
    }

    // ---------------------------------------------------------------- 轉換 ----

    private String toJson(List<DimensionScore> dimensions) {
        try {
            return objectMapper.writeValueAsString(dimensions);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<DimensionScore> fromJson(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String text(LocalTime time) {
        return time == null ? null : time.toString();
    }

    private static LocalTime time(String text) {
        return text == null ? null : LocalTime.parse(text);
    }

    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
