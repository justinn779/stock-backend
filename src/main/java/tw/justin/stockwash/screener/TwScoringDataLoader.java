package tw.justin.stockwash.screener;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.MacroIndicatorRepository;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.scoring.TwScoringInput;

/** 一次讀取多檔股票「到某一天為止」的評分資料，筆數和 /api/scoring 相同。 */
@Repository
public class TwScoringDataLoader {

    private final JdbcTemplate jdbc;
    private final MacroIndicatorRepository macroIndicatorRepository;

    public TwScoringDataLoader(JdbcTemplate jdbc, MacroIndicatorRepository macroIndicatorRepository) {
        this.jdbc = jdbc;
        this.macroIndicatorRepository = macroIndicatorRepository;
    }

    /** 國發會的景氣指標沒有逐日版本，一律用目前最新的。 */
    public List<TwScoringInput> load(Collection<String> codes, LocalDate asOf) {
        Map<String, List<PriceHistory>> prices = prices(codes, asOf, TwScoringInput.PRICE_ROWS);
        Map<String, List<ChipMetric>> chips = latest("chip_metric", "trade_date", TwScoringInput.CHIP_ROWS, codes,
                asOf, (rs, i) -> new ChipMetric(rs.getString("code"), rs.getObject("trade_date", LocalDate.class),
                        rs.getObject("foreign_net_shares", Long.class), rs.getObject("trust_net_shares", Long.class),
                        rs.getObject("dealer_net_shares", Long.class),
                        rs.getObject("institutional_net_shares", Long.class),
                        rs.getObject("margin_balance", Long.class), rs.getObject("margin_balance_change", Long.class),
                        rs.getObject("short_balance", Long.class), rs.getObject("short_balance_change", Long.class),
                        Instant.EPOCH),
                ChipMetric::getCode);
        Map<String, List<FundamentalMetric>> fundamentals = latest("fundamental_metric", "as_of_date", 1, codes, asOf,
                (rs, i) -> new FundamentalMetric(rs.getString("code"), rs.getObject("as_of_date", LocalDate.class),
                        rs.getBigDecimal("pe_ratio"), rs.getBigDecimal("dividend_yield"), rs.getBigDecimal("pb_ratio"),
                        rs.getString("revenue_year_month"), rs.getObject("monthly_revenue", Long.class),
                        rs.getBigDecimal("revenue_mom_pct"), rs.getBigDecimal("revenue_yoy_pct"), Instant.EPOCH),
                FundamentalMetric::getCode);
        var macros = macroIndicatorRepository.findTop24ByOrderByYearMonthDesc();
        return codes.stream().map(code -> new TwScoringInput(code, prices.getOrDefault(code, List.of()),
                chips.getOrDefault(code, List.of()), fundamentals.getOrDefault(code, List.of()), macros)).toList();
    }

    /** 每檔最近 rows 筆日線，由新到舊。 */
    public Map<String, List<PriceHistory>> prices(Collection<String> codes, LocalDate asOf, int rows) {
        return latest("price_history", "trade_date", rows, codes, asOf,
                (rs, i) -> new PriceHistory(rs.getString("code"), rs.getObject("trade_date", LocalDate.class),
                        rs.getBigDecimal("open_price"), rs.getBigDecimal("high_price"), rs.getBigDecimal("low_price"),
                        rs.getBigDecimal("close_price"), rs.getObject("volume", Long.class), Instant.EPOCH),
                PriceHistory::getCode);
    }

    private <T> Map<String, List<T>> latest(String table, String dateColumn, int rows, Collection<String> codes,
            LocalDate asOf, RowMapper<T> mapper, java.util.function.Function<T, String> codeOf) {
        if (codes.isEmpty()) {
            return Map.of();
        }
        List<Object> args = new ArrayList<>(codes);
        args.add(asOf);
        args.add(rows);
        String sql = "SELECT * FROM (SELECT t.*, ROW_NUMBER() OVER (PARTITION BY code ORDER BY " + dateColumn
                + " DESC) AS rn FROM " + table + " t WHERE code IN ("
                + String.join(",", Collections.nCopies(codes.size(), "?")) + ") AND " + dateColumn
                + " <= ?) ranked WHERE rn <= ? ORDER BY code, rn";
        Map<String, List<T>> result = new HashMap<>();
        jdbc.query(sql, mapper, args.toArray())
                .forEach(row -> result.computeIfAbsent(codeOf.apply(row), key -> new ArrayList<>()).add(row));
        return result;
    }
}
