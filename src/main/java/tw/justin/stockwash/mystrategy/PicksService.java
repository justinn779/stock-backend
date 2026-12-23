package tw.justin.stockwash.mystrategy;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.api.ApiException;
import tw.justin.stockwash.scoring.ScoreFormula;
import tw.justin.stockwash.screener.Direction;

/**
 * 依使用者的策略取得今天的選股（back.md BE11，api.md 的 {@code POST /picks}）。
 * <ul>
 * <li>只用最新一天的快照，和試算每天晚上走同一段選股程式（{@link TrialEngine#selectOn}）。</li>
 * <li>最新一天的快照固定留在記憶體（不到 1 MB），不排隊，也不受每日選股影響。每 {@value #RECHECK_MINUTES} 分鐘才查一次有沒有新的一天。</li>
 * <li>後端不儲存使用者的策略。</li>
 * </ul>
 */
@Service
public class PicksService {

    static final long RECHECK_MINUTES = 5;
    /** 範本最低的投入金額；FIXED 的每檔金額不能超過它。今天的選股不用金額，所以不檢查。 */
    private static final long NO_PRINCIPAL = 0;

    static final List<String> NOTES = List.of(
            "用最新一天收盤後的資料選出，隔天開盤才能買進。",
            "基本面與總經當作 0，所以評分和名單可能和每日清單不同。",
            "只選出名單，不考慮你目前持有哪些股票，也不考慮資金。");

    /** api.md 的 {@code Picks}。 */
    public record Picks(LocalDate dataDate, int eligibleCount, @JsonProperty("long") List<Pick> longs,
            @JsonProperty("short") List<Pick> shorts, List<String> notes, String disclaimer) {
    }

    /** api.md 的 {@code Pick}。 */
    public record Pick(int rank, String code, String name, String market, String exchange, Direction direction,
            BigDecimal close, BigDecimal shortScore, BigDecimal midScore, BigDecimal technicalScore,
            BigDecimal chipScore, List<ConditionValue> conditionValues) {
    }

    public record ConditionValue(String indicatorKey, Double value) {
    }

    /** 記憶體裡的最新一天。 */
    record Latest(DailySnapshot day, AdjustmentFactors factors, long checkedAt) {
    }

    private final SnapshotStore snapshots;
    private final CorporateEventStore events;
    private final NamedParameterJdbcTemplate jdbc;
    private volatile Latest latest;

    public PicksService(SnapshotStore snapshots, CorporateEventStore events, JdbcTemplate jdbc) {
        this.snapshots = snapshots;
        this.events = events;
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    /** {@code { strategy: StrategyInput }} */
    public Picks picks(String body) {
        JsonNode root = TrialInput.read(body);
        for (java.util.Iterator<String> it = root.fieldNames(); it.hasNext();) {
            String name = it.next();
            if (!Set.of("strategy").contains(name)) {
                throw new InvalidParameterException(name, "有不認得的設定，請更新網頁後再試");
            }
        }
        if (!root.has("strategy")) {
            throw new InvalidParameterException("strategy", "缺少「" + FieldLabels.name("strategy") + "」，請更新網頁後再試");
        }
        TrialSpec spec = TrialInput.parseStrategy(root.get("strategy"), "strategy.", NO_PRINCIPAL);
        return picks(spec);
    }

    Picks picks(TrialSpec spec) {
        Latest current = latest();
        DailySnapshot day = current.day();
        List<TrialEngine.Selected> selected = TrialEngine.selectOn(day, current.factors(), spec);
        Map<String, BigDecimal> closes = new HashMap<>();
        for (DailySnapshot.Bar b : day.bars()) {
            if (b.traded()) {
                closes.put(b.code(), b.close());
            }
        }
        Map<String, String[]> listing = listing(selected.stream().map(s -> s.stock().code()).distinct().toList());
        List<Pick> longs = new ArrayList<>();
        List<Pick> shorts = new ArrayList<>();
        for (TrialEngine.Selected s : selected) {
            DailySnapshot.Stock stock = s.stock();
            BigDecimal close = closes.get(stock.code());
            double factor = current.factors().on(stock.code(), day.date());
            List<ConditionValue> values = new ArrayList<>();
            for (TrialSpec.Condition c : spec.conditions()) {
                double v = c.key().value(stock, close == null ? Double.NaN : close.doubleValue(), factor);
                values.add(new ConditionValue(c.key().name(), Double.isNaN(v) ? null : v));
            }
            String[] info = listing.getOrDefault(stock.code(), new String[] { null, null });
            Pick pick = new Pick(s.rank(), stock.code(), info[0], "TW", info[1], s.direction(), close,
                    s.shortScore(), stock.midScore(),
                    ScoreFormula.round(ScoreFormula.shortTechnical(stock.rsi(), stock.macd(), stock.ma5(), spec.score())),
                    ScoreFormula.round(stock.chip()), values);
            (s.direction() == Direction.LONG ? longs : shorts).add(pick);
        }
        int eligible = (int) day.stocks().stream().filter(DailySnapshot.Stock::eligible).count();
        return new Picks(day.date(), eligible, longs, shorts, NOTES, TrialSummary.DISCLAIMER);
    }

    /** 最新一天的快照與當天的還原係數；超過檢查間隔才查資料庫有沒有新的一天。 */
    Latest latest() {
        Latest current = latest;
        long now = System.nanoTime();
        if (current != null && now - current.checkedAt() < RECHECK_MINUTES * 60_000_000_000L) {
            return current;
        }
        synchronized (this) {
            current = latest;
            if (current != null && System.nanoTime() - current.checkedAt() < RECHECK_MINUTES * 60_000_000_000L) {
                return current;
            }
            List<LocalDate> dates = snapshots.latestDates(LocalDate.of(9999, 12, 31), 1);
            if (dates.isEmpty()) {
                if (current != null) {
                    return current;
                }
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DATA_NOT_READY", "選股資料還沒準備好，請稍後再試");
            }
            LocalDate date = dates.get(0);
            DailySnapshot day = current != null && current.day().date().equals(date) ? current.day()
                    : snapshots.load(date, date).get(0);
            // 事件官方可能更正，每次檢查都重讀當天（最多幾筆）
            latest = new Latest(day, new AdjustmentFactors(events.between(date, date)), System.nanoTime());
            return latest;
        }
    }

    /** 測試用：下次呼叫重新讀資料庫。 */
    void forget() {
        latest = null;
    }

    /** 代號 → {名稱, 上市櫃}。 */
    private Map<String, String[]> listing(List<String> codes) {
        Map<String, String[]> map = new HashMap<>();
        if (codes.isEmpty()) {
            return map;
        }
        jdbc.query("SELECT code, name, exchange FROM stock_listing WHERE code IN (:codes)",
                new MapSqlParameterSource("codes", codes), rs -> {
                    map.put(rs.getString(1), new String[] { rs.getString(2), rs.getString(3) });
                });
        return map;
    }
}
