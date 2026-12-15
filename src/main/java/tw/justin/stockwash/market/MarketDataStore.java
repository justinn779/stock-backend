package tw.justin.stockwash.market;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 全市場資料的批次讀寫。每天約四千筆，自動產生的主鍵會讓 JPA 無法批次寫入，所以直接用 JDBC。
 * 已存在的列用 UPDATE、沒有的用 INSERT，不整批刪除重寫，避免資料表膨脹。
 */
@Repository
public class MarketDataStore {

    private static final int BATCH = 500;

    private final JdbcTemplate jdbc;

    public MarketDataStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 取得狀態 ----

    public boolean isComplete(MarketSource source, LocalDate date) {
        return "COMPLETE".equals(status(source, date));
    }

    /** 已確認當天兩個市場都沒有資料。 */
    public boolean isNonTradingDay(LocalDate date) {
        return "NO_DATA".equals(status(MarketSource.TWSE_PRICE, date))
                && "NO_DATA".equals(status(MarketSource.TPEX_PRICE, date));
    }

    public boolean isTradingDay(LocalDate date) {
        return isComplete(MarketSource.TWSE_PRICE, date) && isComplete(MarketSource.TPEX_PRICE, date);
    }

    private String status(MarketSource source, LocalDate date) {
        return jdbc.queryForList("SELECT status FROM market_data_day WHERE source = ? AND trade_date = ?",
                String.class, source.name(), date).stream().findFirst().orElse(null);
    }

    /** 資料日（含）以前最近的交易日，新到舊。兩個市場的股價都完成才算。 */
    public List<LocalDate> tradingDays(LocalDate upTo, int limit) {
        return jdbc.queryForList("""
                SELECT a.trade_date FROM market_data_day a
                JOIN market_data_day b ON b.trade_date = a.trade_date AND b.source = 'TPEX_PRICE' AND b.status = 'COMPLETE'
                WHERE a.source = 'TWSE_PRICE' AND a.status = 'COMPLETE' AND a.trade_date <= ?
                ORDER BY a.trade_date DESC LIMIT ?""", LocalDate.class, upTo, limit);
    }

    /**
     * 股價和法人都已完成的日子，用一次查詢跳過，不必每天查好幾次。最近 marginDays 天還要有融資融券才算。
     */
    public Set<LocalDate> fullyCollectedDays(LocalDate from, LocalDate to, int marginDays) {
        Set<LocalDate> result = new HashSet<>(daysWithAll(from, to, "PRICE", "INSTITUTIONAL"));
        Set<LocalDate> withMargin = new HashSet<>(daysWithAll(from, to, "MARGIN"));
        tradingDays(to, marginDays).stream().filter(date -> !withMargin.contains(date)).forEach(result::remove);
        return result;
    }

    private List<LocalDate> daysWithAll(LocalDate from, LocalDate to, String... kinds) {
        List<Object> args = new ArrayList<>();
        for (String kind : kinds) {
            args.add("TWSE_" + kind);
            args.add("TPEX_" + kind);
        }
        int sources = args.size();
        args.addAll(List.of(from, to, sources));
        return jdbc.queryForList("SELECT trade_date FROM market_data_day WHERE source IN ("
                + String.join(",", Collections.nCopies(sources, "?"))
                + ") AND status = 'COMPLETE' AND trade_date BETWEEN ? AND ? GROUP BY trade_date HAVING COUNT(*) = ?",
                LocalDate.class, args.toArray());
    }

    public int completedDays(MarketSource source) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM market_data_day WHERE source = ? AND status = 'COMPLETE'", Integer.class,
                source.name());
        return count == null ? 0 : count;
    }

    /** 最接近的已完成日的筆數，優先用較早的日子；補歷史由新到舊，所以也會用到較晚的日子。 */
    public Optional<Integer> nearestRowCount(MarketSource source, LocalDate date) {
        List<Integer> earlier = jdbc.queryForList("""
                SELECT row_count FROM market_data_day WHERE source = ? AND status = 'COMPLETE' AND trade_date < ?
                ORDER BY trade_date DESC LIMIT 1""", Integer.class, source.name(), date);
        if (!earlier.isEmpty()) {
            return Optional.of(earlier.get(0));
        }
        return jdbc.queryForList("""
                SELECT row_count FROM market_data_day WHERE source = ? AND status = 'COMPLETE' AND trade_date > ?
                ORDER BY trade_date LIMIT 1""", Integer.class, source.name(), date).stream().findFirst();
    }

    public void markComplete(MarketSource source, LocalDate date, int rowCount) {
        mark(source, date, "COMPLETE", rowCount);
    }

    public void markNoData(MarketSource source, LocalDate date) {
        mark(source, date, "NO_DATA", 0);
    }

    private void mark(MarketSource source, LocalDate date, String status, int rowCount) {
        jdbc.update("DELETE FROM market_data_day WHERE source = ? AND trade_date = ?", source.name(), date);
        jdbc.update("INSERT INTO market_data_day (source, trade_date, status, row_count, fetched_at) VALUES (?,?,?,?,?)",
                source.name(), date, status, rowCount, utcNow());
    }

    // ---------------------------------------------------------------- 股票清單 ----

    private record Listing(String name, String exchange, LocalDate seen) {
    }

    /** 補歷史會用到舊資料，所以名稱和市場別只讓較新的日子覆蓋。 */
    public void upsertListings(Exchange exchange, LocalDate date, Collection<MarketRows.Price> rows) {
        Map<String, Listing> known = new HashMap<>();
        jdbc.query("SELECT code, name, exchange, seen_date FROM stock_listing", rs -> {
            known.put(rs.getString(1),
                    new Listing(rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class)));
        });
        List<MarketRows.Price> added = new ArrayList<>();
        List<MarketRows.Price> changed = new ArrayList<>();
        for (MarketRows.Price row : rows) {
            Listing listing = known.get(row.code());
            if (listing == null) {
                added.add(row);
            } else if (!date.isBefore(listing.seen())
                    && !(listing.name().equals(row.name()) && listing.exchange().equals(exchange.name()))) {
                changed.add(row);
            }
        }
        Binder<MarketRows.Price> binder = (ps, row) -> {
            ps.setString(1, row.name());
            ps.setString(2, exchange.name());
            ps.setObject(3, date);
            ps.setString(4, row.code());
        };
        jdbc.batchUpdate("INSERT INTO stock_listing (name, exchange, seen_date, code) VALUES (?,?,?,?)", added, BATCH,
                binder::bind);
        jdbc.batchUpdate("UPDATE stock_listing SET name = ?, exchange = ?, seen_date = ? WHERE code = ?", changed,
                BATCH, binder::bind);
    }

    // ---------------------------------------------------------------- 日線 ----

    public void writePrices(LocalDate date, Collection<MarketRows.Price> rows) {
        LocalDateTime now = utcNow();
        write("price_history", "trade_date", date, rows, MarketRows.Price::code, """
                UPDATE price_history SET open_price = ?, high_price = ?, low_price = ?, close_price = ?, volume = ?,
                turnover = ?, fetched_at = ? WHERE code = ? AND trade_date = ?""", """
                INSERT INTO price_history (open_price, high_price, low_price, close_price, volume, turnover, fetched_at,
                code, trade_date) VALUES (?,?,?,?,?,?,?,?,?)""", (ps, row) -> {
            ps.setBigDecimal(1, row.open());
            ps.setBigDecimal(2, row.high());
            ps.setBigDecimal(3, row.low());
            ps.setBigDecimal(4, row.close());
            ps.setObject(5, row.volume());
            ps.setObject(6, row.turnover());
            ps.setObject(7, now);
            ps.setString(8, row.code());
            ps.setObject(9, date);
        });
    }

    // ---------------------------------------------------------------- 籌碼 ----

    /** @param clearMargin 當天的融資融券還沒有正確取得時，把既有的值清空，避免留下日期錯誤的舊資料 */
    public void writeInstitutional(LocalDate date, Collection<MarketRows.Institutional> rows, boolean clearMargin) {
        LocalDateTime now = utcNow();
        String clear = clearMargin
                ? ", margin_balance = NULL, margin_balance_change = NULL, short_balance = NULL, short_balance_change = NULL"
                : "";
        write("chip_metric", "trade_date", date, rows, MarketRows.Institutional::code, """
                UPDATE chip_metric SET foreign_net_shares = ?, trust_net_shares = ?, dealer_net_shares = ?,
                institutional_net_shares = ?, fetched_at = ?""" + clear + " WHERE code = ? AND trade_date = ?", """
                INSERT INTO chip_metric (foreign_net_shares, trust_net_shares, dealer_net_shares,
                institutional_net_shares, fetched_at, code, trade_date) VALUES (?,?,?,?,?,?,?)""", (ps, row) -> {
            ps.setLong(1, row.foreign());
            ps.setLong(2, row.trust());
            ps.setLong(3, row.dealer());
            ps.setLong(4, row.total());
            ps.setObject(5, now);
            ps.setString(6, row.code());
            ps.setObject(7, date);
        });
    }

    public void writeMargin(LocalDate date, Collection<MarketRows.Margin> rows) {
        LocalDateTime now = utcNow();
        write("chip_metric", "trade_date", date, rows, MarketRows.Margin::code, """
                UPDATE chip_metric SET margin_balance = ?, margin_balance_change = ?, short_balance = ?,
                short_balance_change = ?, fetched_at = ? WHERE code = ? AND trade_date = ?""", """
                INSERT INTO chip_metric (margin_balance, margin_balance_change, short_balance, short_balance_change,
                fetched_at, code, trade_date) VALUES (?,?,?,?,?,?,?)""", (ps, row) -> {
            ps.setObject(1, row.margin());
            ps.setObject(2, row.marginChange());
            ps.setObject(3, row.shortSale());
            ps.setObject(4, row.shortSaleChange());
            ps.setObject(5, now);
            ps.setString(6, row.code());
            ps.setObject(7, date);
        });
    }

    /** 大盤籌碼彙總只算上市。法人和融資分兩次寫入，所以只更新給定的欄位。 */
    public void writeMarketInstitutional(LocalDate date, MarketRows.Institutional total, boolean clearMargin) {
        ensureSummaryRow(date);
        jdbc.update("""
                UPDATE market_chip_summary SET foreign_net_shares = ?, trust_net_shares = ?, dealer_net_shares = ?,
                institutional_net_shares = ?, fetched_at = ? WHERE market = 'TW' AND trade_date = ?""",
                total.foreign(), total.trust(), total.dealer(), total.total(), utcNow(), date);
        if (clearMargin) {
            jdbc.update("""
                    UPDATE market_chip_summary SET margin_balance_total = NULL, margin_balance_change_total = NULL
                    WHERE market = 'TW' AND trade_date = ?""", date);
        }
    }

    public void writeMarketMargin(LocalDate date, long balance, long change) {
        ensureSummaryRow(date);
        jdbc.update("""
                UPDATE market_chip_summary SET margin_balance_total = ?, margin_balance_change_total = ?, fetched_at = ?
                WHERE market = 'TW' AND trade_date = ?""", balance, change, utcNow(), date);
    }

    private void ensureSummaryRow(LocalDate date) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM market_chip_summary WHERE market = 'TW' AND trade_date = ?", Integer.class, date);
        if (count == null || count == 0) {
            jdbc.update("INSERT INTO market_chip_summary (market, trade_date, fetched_at) VALUES ('TW', ?, ?)", date,
                    utcNow());
        }
    }

    /** 刪除日期不是交易日的台股籌碼資料（舊版會把前一日的融資餘額記在當天）。 */
    public int deleteChipOutsideTradingDays(LocalDate from) {
        String condition = " AND trade_date >= ? AND trade_date NOT IN (SELECT trade_date FROM market_data_day"
                + " WHERE source IN ('TWSE_INSTITUTIONAL', 'TPEX_INSTITUTIONAL') AND status = 'COMPLETE')";
        jdbc.update("DELETE FROM market_chip_summary WHERE market = 'TW'" + condition, from);
        return jdbc.update("DELETE FROM chip_metric WHERE " + TwCodes.SQL_IS_TW + condition, from);
    }

    // ---------------------------------------------------------------- 基本面 ----

    public record Fundamental(String code, MarketRows.Valuation valuation, MarketRows.Revenue revenue) {
    }

    public void writeFundamentals(LocalDate date, Collection<Fundamental> rows) {
        LocalDateTime now = utcNow();
        write("fundamental_metric", "as_of_date", date, rows, Fundamental::code, """
                UPDATE fundamental_metric SET pe_ratio = ?, dividend_yield = ?, pb_ratio = ?, revenue_year_month = ?,
                monthly_revenue = ?, revenue_mom_pct = ?, revenue_yoy_pct = ?, fetched_at = ?
                WHERE code = ? AND as_of_date = ?""", """
                INSERT INTO fundamental_metric (pe_ratio, dividend_yield, pb_ratio, revenue_year_month, monthly_revenue,
                revenue_mom_pct, revenue_yoy_pct, fetched_at, code, as_of_date) VALUES (?,?,?,?,?,?,?,?,?,?)""",
                (ps, row) -> {
                    MarketRows.Valuation v = row.valuation();
                    MarketRows.Revenue r = row.revenue();
                    ps.setBigDecimal(1, v == null ? null : v.peRatio());
                    ps.setBigDecimal(2, v == null ? null : v.dividendYield());
                    ps.setBigDecimal(3, v == null ? null : v.pbRatio());
                    ps.setString(4, r == null ? null : r.yearMonth());
                    ps.setObject(5, r == null ? null : r.revenue());
                    ps.setBigDecimal(6, r == null ? null : storablePct(r.momPct()));
                    ps.setBigDecimal(7, r == null ? null : storablePct(r.yoyPct()));
                    ps.setObject(8, now);
                    ps.setString(9, row.code());
                    ps.setObject(10, date);
                });
    }

    /** 前期營收接近 0 時，增減率可能大到超過欄位 DECIMAL(10,4) 的上限，限制在可以存的範圍。 */
    private static BigDecimal storablePct(BigDecimal value) {
        BigDecimal limit = new BigDecimal("999999");
        return value == null ? null : value.min(limit).max(limit.negate());
    }

    // ---------------------------------------------------------------- 保留期限 ----

    /** 只清台股，同一張日線表裡還有美股。 */
    public void purgeBefore(LocalDate cutoff) {
        jdbc.update("DELETE FROM price_history WHERE " + TwCodes.SQL_IS_TW + " AND trade_date < ?", cutoff);
        jdbc.update("DELETE FROM chip_metric WHERE " + TwCodes.SQL_IS_TW + " AND trade_date < ?", cutoff);
        jdbc.update("DELETE FROM market_data_day WHERE trade_date < ?", cutoff);
    }

    public void purgeFundamentals(int rowsPerCode) {
        jdbc.update("""
                DELETE FROM fundamental_metric WHERE id IN (SELECT t.id FROM (
                SELECT id, ROW_NUMBER() OVER (PARTITION BY code ORDER BY as_of_date DESC) AS rn FROM fundamental_metric) t
                WHERE t.rn > ?)""", rowsPerCode);
    }

    // ---------------------------------------------------------------- 共用 ----

    /** 這些代號當中，當天已經有資料的。一律帶著代號查詢，才用得到 (code, 日期) 的唯一索引。 */
    public Set<String> existingCodes(String table, String dateColumn, LocalDate date, Collection<String> codes) {
        Set<String> existing = new HashSet<>();
        List<String> all = new ArrayList<>(codes);
        for (int from = 0; from < all.size(); from += BATCH) {
            List<String> part = all.subList(from, Math.min(all.size(), from + BATCH));
            List<Object> args = new ArrayList<>(part);
            args.add(date);
            existing.addAll(jdbc.queryForList("SELECT code FROM " + table + " WHERE code IN ("
                    + String.join(",", Collections.nCopies(part.size(), "?")) + ") AND " + dateColumn + " = ?",
                    String.class, args.toArray()));
        }
        return existing;
    }

    private interface Binder<T> {
        void bind(PreparedStatement ps, T row) throws SQLException;
    }

    private <T> void write(String table, String dateColumn, LocalDate date, Collection<T> rows,
            Function<T, String> code, String update, String insert, Binder<T> binder) {
        Set<String> existing = existingCodes(table, dateColumn, date, rows.stream().map(code).toList());
        List<T> updates = rows.stream().filter(row -> existing.contains(code.apply(row))).toList();
        List<T> inserts = rows.stream().filter(row -> !existing.contains(code.apply(row))).toList();
        jdbc.batchUpdate(update, updates, BATCH, binder::bind);
        jdbc.batchUpdate(insert, inserts, BATCH, binder::bind);
    }

    private static LocalDateTime utcNow() {
        return LocalDateTime.ofInstant(Instant.now(), ZoneOffset.UTC);
    }
}
