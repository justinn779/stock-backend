package tw.justin.stockwash.strategy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.scoring.TechnicalSnapshot;
import tw.justin.stockwash.scoring.TwScoringInput;
import tw.justin.stockwash.screener.EligibilityService;

/**
 * 分批讀取全市場的日線與法人，換算成每個選股日的 {@link Observation}。
 * 每個選股日只看得到當天以前的列，資格、筆數和指標的起點都和每日選股相同。
 */
@Repository
public class BacktestLoader {

    private static final Logger log = LoggerFactory.getLogger(BacktestLoader.class);
    private static final int BATCH = 50;

    /** 每批開始前呼叫，丟出例外就會停止。 */
    interface OnBatch {
        void before(int done, int total);
    }

    private record Bar(PriceHistory price, long turnover) {
    }

    private final JdbcTemplate jdbc;

    public BacktestLoader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    BacktestData load(BacktestCalendar calendar, java.math.BigDecimal costPct, OnBatch onBatch) {
        BacktestData data = new BacktestData(calendar, costPct);
        // 出現過的股票都算，包含已經下市的，否則等於事先知道誰會活下來
        List<String> codes = jdbc.queryForList("SELECT code FROM stock_listing ORDER BY code", String.class);
        long rows = 0;
        for (int from = 0; from < codes.size(); from += BATCH) {
            onBatch.before(from, codes.size());
            rows += loadBatch(codes.subList(from, Math.min(codes.size(), from + BATCH)), data);
        }
        onBatch.before(codes.size(), codes.size());
        log.info("回測讀取 {} 檔、{} 列", codes.size(), rows);
        return data;
    }

    private long loadBatch(List<String> codes, BacktestData data) {
        LocalDate lastSignal = data.calendar.day(data.calendar.signalDays() - 1);
        LocalDate lastOutcome = data.calendar.outcomeDay(data.calendar.signalDays() - 1);
        Map<String, List<Bar>> bars = new HashMap<>();
        Map<String, List<ChipMetric>> chips = new HashMap<>();
        String in = " WHERE code IN (" + String.join(",", Collections.nCopies(codes.size(), "?"))
                + ") AND trade_date <= ? ORDER BY code, trade_date DESC";
        long[] rows = new long[1];
        jdbc.query("SELECT code, trade_date, open_price, high_price, low_price, close_price, turnover FROM price_history"
                + in, rs -> {
                    rows[0]++;
                    String code = rs.getString(1);
                    bars.computeIfAbsent(code, key -> new ArrayList<>()).add(new Bar(
                            new PriceHistory(code, rs.getObject(2, LocalDate.class), rs.getBigDecimal(3),
                                    rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6), null,
                                    Instant.EPOCH),
                            rs.getLong(7)));
                }, args(codes, lastOutcome));
        jdbc.query("SELECT code, trade_date, institutional_net_shares FROM chip_metric" + in, rs -> {
            rows[0]++;
            String code = rs.getString(1);
            chips.computeIfAbsent(code, key -> new ArrayList<>()).add(new ChipMetric(code,
                    rs.getObject(2, LocalDate.class), null, null, null, rs.getObject(3, Long.class), null, null, null,
                    null, Instant.EPOCH));
        }, args(codes, lastSignal));
        for (String code : codes) {
            observe(code, bars.getOrDefault(code, List.of()), chips.getOrDefault(code, List.of()), data);
        }
        return rows[0];
    }

    private static Object[] args(List<String> codes, LocalDate until) {
        List<Object> args = new ArrayList<>(codes);
        args.add(until);
        return args.toArray();
    }

    /** @param bars 由新到舊；chips 也是 */
    private static void observe(String code, List<Bar> bars, List<ChipMetric> chips, BacktestData data) {
        int size = bars.size();
        List<PriceHistory> prices = bars.stream().map(Bar::price).toList();
        double[] closes = new double[size]; // 由舊到新
        Map<LocalDate, Integer> position = new HashMap<>();
        for (int i = 0; i < size; i++) {
            closes[size - 1 - i] = prices.get(i).getClosePrice().doubleValue();
            position.put(prices.get(i).getTradeDate(), i);
        }
        BacktestCalendar calendar = data.calendar;
        int chipFrom = 0;
        for (int day = calendar.signalDays() - 1; day >= 0; day--) {
            LocalDate date = calendar.day(day);
            while (chipFrom < chips.size() && chips.get(chipFrom).getTradeDate().isAfter(date)) {
                chipFrom++;
            }
            Integer at = position.get(date);
            if (at == null) {
                continue; // 當天沒有成交
            }
            int historyDays = size - at;
            LocalDate turnoverFrom = calendar.windowStart(day, EligibilityService.TURNOVER_DAYS);
            long turnover = 0;
            for (int i = at; i < size && !prices.get(i).getTradeDate().isBefore(turnoverFrom); i++) {
                turnover += bars.get(i).turnover();
            }
            if (!EligibilityService.isEligible(historyDays, turnover)) {
                continue;
            }
            int rows = Math.min(historyDays, TwScoringInput.PRICE_ROWS);
            PriceHistory next = at > 0 && prices.get(at - 1).getTradeDate().equals(calendar.outcomeDay(day))
                    ? prices.get(at - 1) : null;
            data.add(day, new Observation(code, TechnicalSnapshot.of(closes, historyDays - rows, historyDays),
                    prices.subList(at, at + rows), chips.subList(chipFrom, chips.size()), bars.get(at).turnover(),
                    next));
        }
    }
}
