package tw.justin.stockwash.mystrategy;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 範本與範本結果的讀寫（back.md BE12、BE13）。主機在美國、資料庫在東京，所以都是整批讀寫。 */
@Repository
public class TemplateStore {

    /** 一份範本與它的結果（principal → TrialResult 的 JSON 文字）。 */
    public record Row(TemplateInput.Parsed template, Map<Long, String> results, LocalDate resultDate) {
    }

    /** 範本結果算到哪一天與同期大盤。 */
    public record State(LocalDate dataDate, String benchmarkJson) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public TemplateStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 整份取代。內容沒變的範本保留舊結果（新結果算好前繼續提供），其他的結果刪掉。 */
    @Transactional
    public void replaceAll(List<TemplateInput.Parsed> templates) {
        Map<String, String> oldStrategies = new HashMap<>();
        jdbc.query("SELECT template_id, strategy_json FROM my_strategy_template",
                rs -> {
                    oldStrategies.put(rs.getString(1), rs.getString(2));
                });
        jdbc.update("DELETE FROM my_strategy_template");
        Timestamp now = now();
        for (int i = 0; i < templates.size(); i++) {
            TemplateInput.Parsed t = templates.get(i);
            jdbc.update("INSERT INTO my_strategy_template (template_id, sort_order, name, tagline, horizon, "
                    + "strategy_json, validation_json, imported_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", t.id(), i, t.name(),
                    t.tagline(), t.horizon(), t.strategyJson(), t.validationJson(), now);
        }
        List<String> keep = templates.stream().filter(t -> t.strategyJson().equals(oldStrategies.get(t.id())))
                .map(TemplateInput.Parsed::id).toList();
        for (String id : jdbc.queryForList("SELECT DISTINCT template_id FROM my_strategy_template_result",
                String.class)) {
            if (!keep.contains(id)) {
                jdbc.update("DELETE FROM my_strategy_template_result WHERE template_id = ?", id);
            }
        }
    }

    /** 依匯入的順序。 */
    public List<Row> list() {
        Map<String, Map<Long, String>> results = new HashMap<>();
        Map<String, LocalDate> dates = new HashMap<>();
        jdbc.query("SELECT template_id, principal, data_date, result_json FROM my_strategy_template_result", rs -> {
            String id = rs.getString(1);
            results.computeIfAbsent(id, k -> new HashMap<>()).put(rs.getLong(2), rs.getString(4));
            dates.put(id, rs.getObject(3, LocalDate.class));
        });
        return jdbc.query("SELECT template_id, name, tagline, horizon, strategy_json, validation_json "
                + "FROM my_strategy_template ORDER BY sort_order", (rs, i) -> {
                    String id = rs.getString(1);
                    return new Row(new TemplateInput.Parsed(id, rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6)), results.getOrDefault(id, Map.of()), dates.get(id));
                });
    }

    public Optional<State> state() {
        return jdbc.query("SELECT data_date, benchmark_json FROM my_strategy_template_state WHERE id = 1",
                (rs, i) -> new State(rs.getObject(1, LocalDate.class), rs.getString(2))).stream().findFirst();
    }

    /** 一次寫入全部結果，只留最近一次；寫入前後讀到的都是完整的一份。 */
    @Transactional
    public void saveResults(LocalDate dataDate, String benchmarkJson, Map<String, Map<Long, String>> results) {
        Timestamp now = now();
        jdbc.update("DELETE FROM my_strategy_template_result");
        for (Map.Entry<String, Map<Long, String>> t : results.entrySet()) {
            for (Map.Entry<Long, String> r : t.getValue().entrySet()) {
                jdbc.update("INSERT INTO my_strategy_template_result (template_id, principal, data_date, result_json, "
                        + "computed_at) VALUES (?, ?, ?, ?, ?)", t.getKey(), r.getKey(), dataDate, r.getValue(), now);
            }
        }
        jdbc.update("DELETE FROM my_strategy_template_state");
        jdbc.update("INSERT INTO my_strategy_template_state (id, data_date, benchmark_json, computed_at) "
                + "VALUES (1, ?, ?, ?)", dataDate, benchmarkJson, now);
    }

    private Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }
}
