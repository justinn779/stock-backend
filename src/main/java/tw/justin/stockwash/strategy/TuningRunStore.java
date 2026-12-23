package tw.justin.stockwash.strategy;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.strategy.BacktestCalendar.Period;

/** 每週調整的執行紀錄與回測結果。 */
@Repository
public class TuningRunStore {

    public enum Status {
        RUNNING, COMPLETED, INTERRUPTED, FAILED
    }

    public enum Decision {
        ADOPTED, KEPT_NO_BETTER_CANDIDATE, KEPT_CHECK_FAILED, KEPT_AUTO_UPDATE_OFF, KEPT_CHANGED_DURING_RUN,
        INSUFFICIENT_DATA
    }

    public enum Subject {
        CURRENT, CANDIDATE
    }

    /** candidate 開頭的欄位沒有候選時是 null。 */
    public record Run(long id, LocalDate dataDate, Status status, String step, String baseVersion,
            TuningSettings settings, Decision decision, String adoptedVersion, int candidatesTested,
            StrategyParams candidate, String candidateChange, String message, Instant startedAt, Instant finishedAt) {
    }

    public record TradeFilter(Subject subject, LocalDate dataDate) {
    }

    record StoredTrade(Subject subject, Trade trade) {
    }

    private final JdbcTemplate jdbc;

    public TuningRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 執行紀錄 ----

    /** 股價和法人都完成的最近一個交易日。 */
    public Optional<LocalDate> latestCompleteDay() {
        return jdbc.queryForList("""
                SELECT trade_date FROM market_data_day WHERE status = 'COMPLETE'
                AND source IN ('TWSE_PRICE', 'TPEX_PRICE', 'TWSE_INSTITUTIONAL', 'TPEX_INSTITUTIONAL')
                GROUP BY trade_date HAVING COUNT(*) = 4 ORDER BY trade_date DESC LIMIT 1""", LocalDate.class).stream()
                .findFirst();
    }

    /** 拿到鎖之後才呼叫：這時還是 RUNNING 的紀錄都是中斷的。 */
    public void closeInterrupted(Instant now) {
        jdbc.update("""
                UPDATE strategy_run SET status = 'INTERRUPTED', message = '服務重新啟動，執行中斷', finished_at = ?
                WHERE status = 'RUNNING'""", StrategyStore.utc(now));
    }

    public Run create(LocalDate dataDate, String baseVersion, TuningSettings settings, Instant now) {
        jdbc.update("""
                INSERT INTO strategy_run (data_date, status, step, base_version, backtest_days, validation_days,
                min_tuning_trades, min_validation_trades, cost_pct, candidates_tested, started_at)
                VALUES (?, 'RUNNING', 'STARTING', ?,?,?,?,?,?, 0, ?)""", dataDate, baseVersion,
                settings.backtestDays(), settings.validationDays(), settings.minTuningTrades(),
                settings.minValidationTrades(), settings.costPct(), StrategyStore.utc(now));
        return latest(1).get(0); // 持有鎖的時候才會新增，所以最新的就是這一筆
    }

    public void step(long id, String step) {
        jdbc.update("UPDATE strategy_run SET step = ? WHERE id = ?", step, id);
    }

    public void stop(long id, Status status, String message, Instant now) {
        jdbc.update("UPDATE strategy_run SET status = ?, message = ?, finished_at = ? WHERE id = ? AND status = 'RUNNING'",
                status.name(), message, StrategyStore.utc(now), id);
    }

    public void complete(long id, Decision decision, String adoptedVersion, Tuner.Outcome outcome, Instant now) {
        Tuner.Evaluation best = outcome == null ? null : outcome.best();
        StrategyParams p = best == null ? null : best.params();
        jdbc.update("""
                UPDATE strategy_run SET status = 'COMPLETED', step = 'DONE', decision = ?, adopted_version = ?,
                candidates_tested = ?, candidate_change = ?, candidate_rsi_weight = ?, candidate_macd_weight = ?,
                candidate_ma5_weight = ?, candidate_technical_weight = ?, candidate_entry_threshold = ?,
                finished_at = ? WHERE id = ?""", decision.name(), adoptedVersion,
                outcome == null ? 0 : outcome.candidatesTested(), best == null ? null : best.changeSummary(),
                p == null ? null : p.rsiWeight(), p == null ? null : p.macdWeight(), p == null ? null : p.ma5Weight(),
                p == null ? null : p.technicalWeight(), p == null ? null : p.entryThreshold(),
                StrategyStore.utc(now), id);
    }

    public Optional<Run> find(long id) {
        return jdbc.query("SELECT * FROM strategy_run WHERE id = ?", TuningRunStore::toRun, id).stream().findFirst();
    }

    /** 新到舊。 */
    public List<Run> latest(int limit) {
        return jdbc.query("SELECT * FROM strategy_run ORDER BY id DESC LIMIT ?", TuningRunStore::toRun, limit);
    }

    /** 這個資料日最近一次完成的執行。 */
    public Optional<Run> completed(LocalDate dataDate) {
        return jdbc.query("""
                SELECT * FROM strategy_run WHERE data_date = ? AND status = 'COMPLETED' ORDER BY id DESC LIMIT 1""",
                TuningRunStore::toRun, dataDate).stream().findFirst();
    }

    /** 這個版本最近一次的回測：當時的目前版本，或在那次執行換上的候選。 */
    public Optional<Run> latestBacktestOf(String version) {
        return jdbc.query("""
                SELECT * FROM strategy_run r WHERE status = 'COMPLETED' AND (base_version = ? OR adopted_version = ?)
                AND EXISTS (SELECT 1 FROM strategy_backtest b WHERE b.run_id = r.id) ORDER BY id DESC LIMIT 1""",
                TuningRunStore::toRun, version, version).stream().findFirst();
    }

    /** 促成更換的執行永久保留。 */
    public void purgeStartedBefore(Instant cutoff) {
        String old = " IN (SELECT id FROM strategy_run WHERE started_at < ? AND adopted_version IS NULL)";
        for (String table : List.of("strategy_trade", "strategy_check", "strategy_backtest")) {
            jdbc.update("DELETE FROM " + table + " WHERE run_id" + old, StrategyStore.utc(cutoff));
        }
        jdbc.update("DELETE FROM strategy_run WHERE started_at < ? AND adopted_version IS NULL",
                StrategyStore.utc(cutoff));
    }

    private static Run toRun(ResultSet rs, int i) throws SQLException {
        boolean hasCandidate = rs.getObject("candidate_rsi_weight") != null;
        String decision = rs.getString("decision");
        return new Run(rs.getLong("id"), rs.getObject("data_date", LocalDate.class),
                Status.valueOf(rs.getString("status")), rs.getString("step"), rs.getString("base_version"),
                new TuningSettings(rs.getInt("backtest_days"), rs.getInt("validation_days"),
                        rs.getInt("min_tuning_trades"), rs.getInt("min_validation_trades"),
                        rs.getBigDecimal("cost_pct")),
                decision == null ? null : Decision.valueOf(decision), rs.getString("adopted_version"),
                rs.getInt("candidates_tested"), hasCandidate ? StrategyStore.toParams(rs, "candidate_") : null,
                StrategyTexts.renameLegacy(rs.getString("candidate_change")), rs.getString("message"), StrategyStore.instant(rs, "started_at"),
                StrategyStore.instant(rs, "finished_at"));
    }

    // ---------------------------------------------------------------- 回測結果 ----

    /** 保存數字與條件，並用這次的逐筆明細取代上一次的。 */
    public void saveResults(long runId, Tuner.Outcome outcome) {
        jdbc.update("DELETE FROM strategy_trade");
        save(runId, Subject.CURRENT, outcome.current());
        if (outcome.best() != null) {
            save(runId, Subject.CANDIDATE, outcome.best());
        }
        int seq = 0;
        for (AdoptionRule.Check check : outcome.checks()) {
            jdbc.update("""
                    INSERT INTO strategy_check (run_id, seq, code, passed, candidate_value, reference_value)
                    VALUES (?,?,?,?,?,?)""", runId, seq++, check.code().name(), check.passed(),
                    check.candidateValue(), check.referenceValue());
        }
    }

    private void save(long runId, Subject subject, Tuner.Evaluation evaluation) {
        save(runId, subject, Period.TUNING, evaluation.tuning());
        if (evaluation.validation() != null) {
            save(runId, subject, Period.VALIDATION, evaluation.validation());
            save(runId, subject, Period.FULL, evaluation.full());
        }
        jdbc.batchUpdate("""
                INSERT INTO strategy_trade (run_id, subject, data_date, direction, rank_no, code, short_score,
                mid_score, expected_move_pct, outcome_date, status, open_price, target_price, stop_price, high_price,
                low_price, close_price, net_return_pct) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                evaluation.trades(), 500, (PreparedStatement ps, Trade t) -> {
                    Trade.Result r = t.result();
                    Object[] values = { runId, subject.name(), t.dataDate(), t.direction().name(), t.rank(), t.code(),
                            t.shortScore(), t.midScore(), t.expectedMovePct(), t.outcomeDate(), r.status().name(),
                            r.open(), r.target(), r.stop(), r.high(), r.low(), r.close(), r.netReturnPct() };
                    for (int i = 0; i < values.length; i++) {
                        if (i >= 11) {
                            ps.setBigDecimal(i + 1, (java.math.BigDecimal) values[i]);
                        } else {
                            ps.setObject(i + 1, values[i]);
                        }
                    }
                });
    }

    private void save(long runId, Subject subject, Period period, BacktestStats s) {
        jdbc.update("""
                INSERT INTO strategy_backtest (run_id, subject, period, from_date, to_date, last_outcome_date,
                signal_days, success, failed, missed, excluded, avg_net_return_pct, max_drawdown_pct,
                control_success_rate, control_avg_net_return_pct, control_sample)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""", runId, subject.name(), period.name(), s.from(), s.to(),
                s.lastOutcomeDate(), s.signalDays(), s.success(), s.failed(), s.missed(), s.excluded(),
                s.avgNetReturnPct(), s.maxDrawdownPct(), s.controlSuccessRate(), s.controlAvgNetReturnPct(),
                s.controlSample());
    }

    Map<Period, BacktestStats> backtests(long runId, Subject subject) {
        Map<Period, BacktestStats> result = new EnumMap<>(Period.class);
        jdbc.query("SELECT * FROM strategy_backtest WHERE run_id = ? AND subject = ?", rs -> {
            result.put(Period.valueOf(rs.getString("period")),
                    new BacktestStats(rs.getObject("from_date", LocalDate.class),
                            rs.getObject("to_date", LocalDate.class),
                            rs.getObject("last_outcome_date", LocalDate.class), rs.getInt("signal_days"),
                            rs.getInt("success"), rs.getInt("failed"), rs.getInt("missed"), rs.getInt("excluded"),
                            rs.getBigDecimal("avg_net_return_pct"), rs.getBigDecimal("max_drawdown_pct"),
                            rs.getBigDecimal("control_success_rate"), rs.getBigDecimal("control_avg_net_return_pct"),
                            rs.getInt("control_sample")));
        }, runId, subject.name());
        return result;
    }

    List<AdoptionRule.Check> checks(long runId) {
        return jdbc.query("SELECT * FROM strategy_check WHERE run_id = ? ORDER BY seq",
                (rs, i) -> new AdoptionRule.Check(AdoptionRule.Code.valueOf(rs.getString("code")),
                        rs.getBoolean("passed"), rs.getBigDecimal("candidate_value"),
                        rs.getBigDecimal("reference_value")),
                runId);
    }

    // ---------------------------------------------------------------- 逐筆明細 ----

    private static String where(long runId, TradeFilter filter, List<Object> args) {
        args.add(runId);
        String sql = " FROM strategy_trade WHERE run_id = ?";
        if (filter.subject() != null) {
            sql += " AND subject = ?";
            args.add(filter.subject().name());
        }
        if (filter.dataDate() != null) {
            sql += " AND data_date = ?";
            args.add(filter.dataDate());
        }
        return sql;
    }

    public long countTrades(long runId, TradeFilter filter) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT COUNT(*)" + where(runId, filter, args);
        Long count = jdbc.queryForObject(sql, Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    /** CURRENT 在前，再依日期、方向（先偏多）、名次。 */
    List<StoredTrade> trades(long runId, TradeFilter filter, int page, int size) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT *" + where(runId, filter, args)
                + " ORDER BY subject DESC, data_date, direction, rank_no LIMIT ? OFFSET ?";
        args.add(size);
        args.add((long) page * size);
        return jdbc.query(sql, (rs, i) -> new StoredTrade(Subject.valueOf(rs.getString("subject")),
                new Trade(rs.getObject("data_date", LocalDate.class), Direction.valueOf(rs.getString("direction")),
                        rs.getInt("rank_no"), rs.getString("code"), rs.getBigDecimal("short_score"),
                        rs.getBigDecimal("mid_score"), rs.getBigDecimal("expected_move_pct"),
                        rs.getObject("outcome_date", LocalDate.class),
                        new Trade.Result(Trade.Status.valueOf(rs.getString("status")), rs.getBigDecimal("open_price"),
                                rs.getBigDecimal("target_price"), rs.getBigDecimal("stop_price"),
                                rs.getBigDecimal("high_price"), rs.getBigDecimal("low_price"),
                                rs.getBigDecimal("close_price"), rs.getBigDecimal("net_return_pct")))),
                args.toArray());
    }
}
