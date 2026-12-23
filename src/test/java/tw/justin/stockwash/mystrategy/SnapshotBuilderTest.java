package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.PriceHistory;

/**
 * 從資料庫分段補算的快照，必須和「全部歷史都在記憶體」算出的完全相同（同一份位元組）。
 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:snapshotbuild;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
class SnapshotBuilderTest {

    private static final int DAYS = 300;

    @Autowired
    SnapshotBuilder builder;
    @Autowired
    SnapshotStore store;
    @Autowired
    JdbcTemplate jdbc;

    private final List<LocalDate> calendar = new ArrayList<>();
    private final Map<String, List<SnapshotCalculator.Bar>> bars = new HashMap<>();
    private final Map<String, List<ChipMetric>> chips = new HashMap<>();

    @BeforeEach
    void seed() {
        for (String table : List.of("strategy_snapshot", "price_history", "chip_metric", "market_data_day",
                "stock_listing")) {
            jdbc.update("DELETE FROM " + table);
        }
        for (LocalDate d = LocalDate.of(2025, 10, 1); calendar.size() < DAYS; d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                calendar.add(d);
                for (String source : List.of("TWSE_PRICE", "TPEX_PRICE")) {
                    jdbc.update("INSERT INTO market_data_day (source, trade_date, status, row_count, fetched_at) "
                            + "VALUES (?, ?, 'COMPLETE', 1, CURRENT_TIMESTAMP)", source, d);
                }
            }
        }
        // 2330：一直符合資格；6488：只有第 230～250 天成交金額夠大；1101：第 260～265 天停牌；2002：最後 20 天下市
        stock("2330", 0, DAYS, i -> 3_000_000_000L, true);
        stock("6488", 0, DAYS, i -> i >= 230 && i <= 250 ? 3_000_000_000L : 1_000_000L, false);
        stock("1101", 0, DAYS, i -> i >= 260 && i <= 265 ? -1 : 3_000_000_000L, true);
        stock("2002", 0, DAYS - 20, i -> 3_000_000_000L, false);
        stock("8299", 200, DAYS, i -> 3_000_000_000L, true); // 剛上市，歷史不足 60 天
    }

    private interface Turnover {
        long on(int day);
    }

    private void stock(String code, int from, int to, Turnover turnover, boolean withChips) {
        jdbc.update("INSERT INTO stock_listing (code, name, exchange, seen_date) VALUES (?, ?, 'TWSE', ?)", code, code,
                calendar.get(from));
        for (int i = from; i < to; i++) {
            long t = turnover.on(i);
            if (t < 0) {
                continue; // 停牌
            }
            double wave = 100 + 10 * Math.sin(i / 7.0 + code.hashCode() % 5) + i * 0.05;
            BigDecimal close = BigDecimal.valueOf(wave).setScale(2, RoundingMode.HALF_UP);
            BigDecimal open = close.subtract(BigDecimal.valueOf(0.5));
            BigDecimal high = close.add(BigDecimal.ONE);
            BigDecimal low = open.subtract(BigDecimal.ONE);
            long volume = 1000L + (i * 37L % 500);
            LocalDate day = calendar.get(i);
            jdbc.update("INSERT INTO price_history (code, trade_date, open_price, high_price, low_price, close_price, "
                    + "volume, turnover, fetched_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)", code, day,
                    open, high, low, close, volume, t);
            bars.computeIfAbsent(code, k -> new ArrayList<>()).add(new SnapshotCalculator.Bar(
                    new PriceHistory(code, day, open, high, low, close, volume, Instant.EPOCH), t));
            if (withChips && i % 3 != 0) {
                long net = (long) (Math.cos(i / 3.0) * 1_000_000);
                jdbc.update("INSERT INTO chip_metric (code, trade_date, foreign_net_shares, institutional_net_shares, "
                        + "fetched_at) VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)", code, day, net / 2, net);
                chips.computeIfAbsent(code, k -> new ArrayList<>()).add(new ChipMetric(code, day, net / 2, null, null,
                        net, null, null, null, null, Instant.EPOCH));
            }
        }
    }

    private LocalDate turnoverFrom(int at) {
        return calendar.get(at - 19);
    }

    private Set<String> eligibleOn(int at) {
        Set<String> codes = new HashSet<>();
        SnapshotCalculator.calculate(calendar.get(at), turnoverFrom(at), bars, chips, Set.of()).stocks().stream()
                .filter(DailySnapshot.Stock::eligible).forEach(s -> codes.add(s.code()));
        return codes;
    }

    private DailySnapshot expected(int at) {
        Set<String> recent = new HashSet<>();
        for (int k = at - SnapshotBuilder.RECENT_DAYS; k < at; k++) {
            recent.addAll(eligibleOn(k));
        }
        return SnapshotCalculator.calculate(calendar.get(at), turnoverFrom(at), bars, chips, recent);
    }

    @Test
    void chunkedBuildEqualsFullHistoryCalculation() {
        LocalDate dataDate = calendar.get(DAYS - 1);
        SnapshotBuilder.Result result = builder.buildMissing(dataDate, 45, () -> false);
        assertThat(result.built()).isEqualTo(45);
        assertThat(result.missing()).isEqualTo(SnapshotBuilder.SNAPSHOT_DAYS - 45);
        List<DailySnapshot> loaded = store.load(calendar.get(DAYS - 45), dataDate);
        assertThat(loaded).hasSize(45);
        for (int i = 0; i < loaded.size(); i++) {
            int at = DAYS - 45 + i;
            assertThat(loaded.get(i).encode()).as("第 %d 天", at).isEqualTo(expected(at).encode());
        }
        // 6488 在第 250 天之後不符合，但 61 天內曾符合，所以仍在快照裡；2002 下市後只剩不在日線裡
        DailySnapshot last = loaded.get(loaded.size() - 1);
        assertThat(last.stocks()).extracting(DailySnapshot.Stock::code).contains("6488").doesNotContain("2002");
        assertThat(last.stocks()).filteredOn(s -> s.code().equals("6488")).singleElement()
                .satisfies(s -> assertThat(s.eligible()).isFalse());
        // 8299 第 255 天只有 55 天歷史，不符合；最後一天已有 100 天
        assertThat(loaded.get(0).stocks()).filteredOn(s -> s.code().equals("8299")).isEmpty();
        assertThat(loaded.get(0).bars()).extracting(DailySnapshot.Bar::code).contains("8299");
        assertThat(last.stocks()).filteredOn(s -> s.code().equals("8299")).singleElement()
                .satisfies(s -> assertThat(s.eligible()).isTrue());
        // 停牌那幾天沒有 1101
        DailySnapshot suspended = loaded.get(262 - (DAYS - 45));
        assertThat(suspended.bars()).extracting(DailySnapshot.Bar::code).doesNotContain("1101");
    }

    @Test
    void secondRunOnlyBuildsWhatIsMissingAndStopsWhenCancelled() {
        LocalDate dataDate = calendar.get(DAYS - 1);
        builder.buildMissing(dataDate, 5, () -> false);
        assertThat(builder.buildMissing(dataDate, 5, () -> false).built()).isEqualTo(5);
        assertThat(store.currentDates(calendar.get(0), dataDate)).hasSize(10);
        assertThat(builder.buildMissing(dataDate, 30, () -> true).built()).isZero();
    }

    @Test
    void laterDataDoesNotChangeAnEarlierSnapshot() {
        // 先在只有到第 250 天的資料時算第 250 天，再加入之後的極端股價、法人與除權息，重算結果要完全相同
        int at = 250;
        jdbc.update("DELETE FROM price_history WHERE trade_date > ?", calendar.get(at));
        jdbc.update("DELETE FROM chip_metric WHERE trade_date > ?", calendar.get(at));
        builder.buildMissing(calendar.get(at), 1, () -> false);
        byte[] before = store.load(calendar.get(at), calendar.get(at)).get(0).encode();

        for (int i = at + 1; i < at + 10; i++) {
            jdbc.update("INSERT INTO price_history (code, trade_date, open_price, high_price, low_price, close_price, "
                    + "volume, turnover, fetched_at) VALUES ('2330', ?, 9000, 9999, 1, 5000, 99999999, 9000000000000, "
                    + "CURRENT_TIMESTAMP)", calendar.get(i));
            jdbc.update("INSERT INTO chip_metric (code, trade_date, foreign_net_shares, institutional_net_shares, "
                    + "fetched_at) VALUES ('2330', ?, 999999999, 999999999, CURRENT_TIMESTAMP)", calendar.get(i));
        }
        jdbc.update("INSERT INTO corporate_event (code, event_date, event_type, prev_close, reference_price, exchange, "
                + "updated_at) VALUES ('2330', ?, 'DIVIDEND', 100, 50, 'TWSE', CURRENT_TIMESTAMP)", calendar.get(at + 1));
        jdbc.update("DELETE FROM strategy_snapshot");
        builder.buildMissing(calendar.get(at), 1, () -> false);
        assertThat(store.load(calendar.get(at), calendar.get(at)).get(0).encode()).isEqualTo(before);
        jdbc.update("DELETE FROM corporate_event");
    }
}
