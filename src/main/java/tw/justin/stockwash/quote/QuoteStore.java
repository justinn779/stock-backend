package tw.justin.stockwash.quote;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 報價的存取。後端和資料庫在不同洲，每次往返約 0.2 秒，所以都是整批讀寫。時間一律存 UTC。 */
@Component
public class QuoteStore {

    private static final int RAW_RETENTION_DAYS = 7;
    private static final int CLEAN_RETENTION_DAYS = 30;

    private final JdbcTemplate jdbc;

    public QuoteStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @param close 當天沒有成交時是 null */
    public record DailyClose(LocalDate date, BigDecimal close, Instant fetchedAt) {
    }

    public record HistoryPoint(Instant tradeTime, BigDecimal price) {
    }

    /** 每檔最新的一筆，啟動時載入記憶體。 */
    public List<LiveQuote> latest() {
        return jdbc.query("""
                SELECT c.* FROM clean_quotes c JOIN (SELECT MAX(id) AS id FROM clean_quotes WHERE source IS NOT NULL
                GROUP BY market, symbol) m ON m.id = c.id""", (rs, i) -> {
            String check = rs.getString("check_source");
            String type = rs.getString("reference_type");
            return new LiveQuote(rs.getString("market"), rs.getString("symbol"),
                    QuoteOrigin.valueOf(rs.getString("source")), rs.getBigDecimal("price"),
                    rs.getObject("trade_date", LocalDate.class), instant(rs, "trade_time"), instant(rs, "fetched_at"),
                    rs.getInt("source_count"), check == null ? null : QuoteOrigin.valueOf(check),
                    rs.getBigDecimal("max_deviation_pct"), null, rs.getBigDecimal("reference_price"),
                    type == null ? null : ReferenceType.valueOf(type));
        });
    }

    public void saveAdopted(List<LiveQuote> quotes) {
        jdbc.batchUpdate("""
                INSERT INTO clean_quotes (symbol, market, price, source_count, max_deviation_pct, ts, trade_date,
                trade_time, fetched_at, source, check_source, reference_price, reference_type)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)""", quotes.stream().map(q -> new Object[] { q.code(), q.market(),
                q.price(), q.sourceCount(), q.deviationPct(), utc(q.fetchedAt()), q.tradeDate(), utc(q.tradeTime()),
                utc(q.fetchedAt()), q.source().name(), name(q.checkSource()), q.reference(),
                name(q.referenceType()) }).toList());
    }

    /** 內容沒變，但已經可以當收盤價：只更新最新一筆的抓取時間，重新啟動後才知道它是收盤價。 */
    public void confirmClose(List<LiveQuote> quotes) {
        jdbc.batchUpdate("""
                UPDATE clean_quotes SET fetched_at = ? WHERE id = (SELECT MAX(id) FROM clean_quotes
                WHERE market = ? AND symbol = ? AND source IS NOT NULL)""", quotes.stream()
                .map(q -> new Object[] { utc(q.fetchedAt()), q.market(), q.code() }).toList());
    }

    public void saveRaw(String market, Collection<SourceQuote> quotes, Instant fetchedAt) {
        jdbc.batchUpdate("INSERT INTO raw_quotes (symbol, market, source, price, source_ts, fetched_at)"
                + " VALUES (?,?,?,?,?,?)", quotes.stream().map(q -> new Object[] { q.code(), market,
                        q.origin().name(), q.price(), utc(q.tradeTime()), utc(fetchedAt) }).toList());
    }

    /** 最近 50 個成交時間點，舊到新。同一筆成交只算一次。 */
    public List<HistoryPoint> history(String code) {
        List<HistoryPoint> points = new ArrayList<>(jdbc.query("""
                SELECT c.trade_time, c.price FROM clean_quotes c JOIN (SELECT MAX(id) AS id FROM clean_quotes
                WHERE symbol = ? AND source IS NOT NULL GROUP BY trade_time) m ON m.id = c.id
                ORDER BY c.trade_time DESC LIMIT 50""",
                (rs, i) -> new HistoryPoint(instant(rs, "trade_time"), rs.getBigDecimal("price")), code));
        Collections.reverse(points);
        return points;
    }

    /** 從 from 起的日線收盤，每檔由新到舊。 */
    public Map<String, List<DailyClose>> dailyCloses(Collection<String> codes, LocalDate from) {
        Map<String, List<DailyClose>> result = new HashMap<>();
        if (codes.isEmpty()) {
            return result;
        }
        List<Object> args = new ArrayList<>(codes);
        args.add(from);
        jdbc.query("SELECT code, trade_date, close_price, fetched_at FROM price_history WHERE code IN ("
                + String.join(",", Collections.nCopies(codes.size(), "?"))
                + ") AND trade_date >= ? ORDER BY trade_date DESC", rs -> {
                    result.computeIfAbsent(rs.getString("code"), k -> new ArrayList<>())
                            .add(new DailyClose(rs.getObject("trade_date", LocalDate.class),
                                    rs.getBigDecimal("close_price"), instant(rs, "fetched_at")));
                }, args.toArray());
        return result;
    }

    /** 台股已確認狀態的日子：true 是交易日，false 是休市。兩個市場都要確認過。 */
    public Map<LocalDate, Boolean> knownTwDays(LocalDate from) {
        Map<LocalDate, Boolean> result = new HashMap<>();
        jdbc.query("""
                SELECT a.trade_date, a.status FROM market_data_day a JOIN market_data_day b
                ON b.trade_date = a.trade_date AND b.source = 'TPEX_PRICE' AND b.status = a.status
                WHERE a.source = 'TWSE_PRICE' AND a.trade_date >= ?""", rs -> {
            result.put(rs.getObject("trade_date", LocalDate.class), "COMPLETE".equals(rs.getString("status")));
        }, from);
        return result;
    }

    /** 每分鐘抓一次會持續增加，所以要清理。每檔最新一筆一定保留。 */
    public void deleteOld(Instant now) {
        jdbc.update("DELETE FROM raw_quotes WHERE fetched_at < ? AND id NOT IN"
                + " (SELECT MAX(id) FROM raw_quotes GROUP BY market, symbol)", utc(now.minusSeconds(
                        RAW_RETENTION_DAYS * 86_400L)));
        jdbc.update("DELETE FROM clean_quotes WHERE ts < ? AND id NOT IN"
                + " (SELECT MAX(id) FROM clean_quotes GROUP BY market, symbol)", utc(now.minusSeconds(
                        CLEAN_RETENTION_DAYS * 86_400L)));
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
