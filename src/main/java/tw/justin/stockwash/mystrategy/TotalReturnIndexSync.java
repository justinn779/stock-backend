package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.EventReportClient;
import tw.justin.stockwash.market.MarketHttpClient;

/**
 * 加權股價報酬指數（含股利，BE2）。存進現有的 {@code index_price_history}，代號 {@code TAIEX_TR}，
 * 不影響現有的 {@code TAIEX} 和它的 API。每月一次請求；每次重抓最新一天所在的月份和上個月。
 */
@Service
public class TotalReturnIndexSync {

    public static final String INDEX_CODE = "TAIEX_TR";

    private static final Logger log = LoggerFactory.getLogger(TotalReturnIndexSync.class);

    private final EventReportClient client;
    private final MarketHttpClient http;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public TotalReturnIndexSync(EventReportClient client, MarketHttpClient http, JdbcTemplate jdbc, Clock clock) {
        this.client = client;
        this.http = http;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** @return 這次寫入或更新的天數 */
    public int syncThrough(LocalDate dataDate, BooleanSupplier cancelled) {
        LocalDate latest = jdbc.queryForObject("SELECT MAX(trade_date) FROM index_price_history WHERE index_code = ?",
                LocalDate.class, INDEX_CODE);
        LocalDate from = (latest == null ? dataDate.minusDays(CorporateEventSync.HISTORY_DAYS) : latest.minusMonths(1))
                .withDayOfMonth(1);
        return http.patiently(() -> {
            int total = 0;
            for (LocalDate month = from; !month.isAfter(dataDate); month = month.plusMonths(1)) {
                if (cancelled.getAsBoolean()) {
                    break;
                }
                List<DayClose> days = new ArrayList<>();
                for (EventReportClient.Table table : client.totalReturnIndex(month)) {
                    days.addAll(read(table));
                }
                total += save(days.stream().filter(d -> !d.date().isAfter(dataDate)).toList());
            }
            log.info("{}：{} 起寫入 {} 天", INDEX_CODE, from, total);
            return total;
        }, cancelled);
    }

    /** 最新一天的指數日期。 */
    public java.util.Optional<LocalDate> latest() {
        return java.util.Optional.ofNullable(jdbc.queryForObject(
                "SELECT MAX(trade_date) FROM index_price_history WHERE index_code = ?", LocalDate.class, INDEX_CODE));
    }

    /** 依日期的收盤指數，兩端都含。 */
    public java.util.Map<LocalDate, BigDecimal> between(LocalDate from, LocalDate to) {
        java.util.Map<LocalDate, BigDecimal> result = new java.util.HashMap<>();
        jdbc.query("SELECT trade_date, close_price FROM index_price_history WHERE index_code = ? "
                + "AND trade_date BETWEEN ? AND ?", rs -> {
                    result.put(rs.getObject(1, LocalDate.class), rs.getBigDecimal(2));
                }, INDEX_CODE, from, to);
        return result;
    }

    /** 已有資料日（含）的指數。 */
    public boolean isCurrent(LocalDate dataDate) {
        LocalDate latest = jdbc.queryForObject("SELECT MAX(trade_date) FROM index_price_history WHERE index_code = ?",
                LocalDate.class, INDEX_CODE);
        return latest != null && !latest.isBefore(dataDate);
    }

    record DayClose(LocalDate date, BigDecimal close) {
    }

    /** 欄位用標題找：「日　期」（中間是全形空白）與「…報酬指數」。 */
    static List<DayClose> read(EventReportClient.Table table) {
        int date = -1;
        int close = -1;
        for (int i = 0; i < table.fields().size(); i++) {
            String h = table.fields().get(i).replace("　", "").replace(" ", "");
            if (h.contains("日期") && date < 0) {
                date = i;
            } else if (h.contains("報酬指數") && close < 0) {
                close = i;
            }
        }
        if (date < 0 || close < 0) {
            throw new IllegalArgumentException("報酬指數表找不到日期或指數欄位：" + table.fields());
        }
        List<DayClose> days = new ArrayList<>();
        for (List<String> row : table.rows()) {
            String value = row.size() > close ? row.get(close).replace(",", "").strip() : "";
            if (value.isEmpty() || value.startsWith("-")) {
                continue;
            }
            days.add(new DayClose(RocDates.parse(row.get(date)), new BigDecimal(value)));
        }
        return days;
    }

    /** 一個月份整批寫入：先讀出已有的日期，再分成更新與新增兩批，避免每天一次往返東京。 */
    private int save(List<DayClose> days) {
        if (days.isEmpty()) {
            return 0;
        }
        LocalDate first = days.stream().map(DayClose::date).min(LocalDate::compareTo).orElseThrow();
        LocalDate last = days.stream().map(DayClose::date).max(LocalDate::compareTo).orElseThrow();
        java.util.Set<LocalDate> existing = new java.util.HashSet<>(jdbc.queryForList(
                "SELECT trade_date FROM index_price_history WHERE index_code = ? AND trade_date BETWEEN ? AND ?",
                LocalDate.class, INDEX_CODE, first, last));
        Timestamp now = Timestamp.valueOf(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        jdbc.batchUpdate("UPDATE index_price_history SET close_price = ?, fetched_at = ? WHERE index_code = ? "
                + "AND trade_date = ?", days.stream().filter(d -> existing.contains(d.date()))
                        .map(d -> new Object[] { d.close(), now, INDEX_CODE, d.date() }).toList());
        jdbc.batchUpdate("INSERT INTO index_price_history (index_code, trade_date, close_price, fetched_at) "
                + "VALUES (?, ?, ?, ?)", days.stream().filter(d -> !existing.contains(d.date()))
                        .map(d -> new Object[] { INDEX_CODE, d.date(), d.close(), now }).toList());
        return days.size();
    }
}
