package tw.justin.stockwash.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tw.justin.stockwash.mystrategy.AdjustmentFactors;
import tw.justin.stockwash.mystrategy.DailySnapshot;
import tw.justin.stockwash.mystrategy.SnapshotBuilder;
import tw.justin.stockwash.mystrategy.SnapshotStore;
import tw.justin.stockwash.mystrategy.TrialEngine;
import tw.justin.stockwash.mystrategy.TrialSpec;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;

/**
 * back.md「一定要有的單元測試」第一項：v1 設定下，我的策略的試算和 004 的 {@link Backtester} 逐筆相同。
 * 同一份資料庫，一邊走快照與試算引擎，一邊走 004 的載入與回測。
 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:trialv1;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
class TrialMatchesBacktesterTest {

    private static final int DAYS = 260;
    private static final int SIGNAL_DAYS = 60;
    private static final BigDecimal COST = new BigDecimal("0.585");

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    SnapshotBuilder builder;
    @Autowired
    SnapshotStore store;
    @Autowired
    BacktestLoader loader;

    private final List<LocalDate> calendar = new ArrayList<>();

    @BeforeEach
    void seed() {
        for (String table : List.of("strategy_snapshot", "price_history", "chip_metric", "market_data_day",
                "stock_listing")) {
            jdbc.update("DELETE FROM " + table);
        }
        for (LocalDate d = LocalDate.of(2025, 11, 3); calendar.size() < DAYS; d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                calendar.add(d);
                for (String source : List.of("TWSE_PRICE", "TPEX_PRICE")) {
                    jdbc.update("INSERT INTO market_data_day (source, trade_date, status, row_count, fetched_at) "
                            + "VALUES (?, ?, 'COMPLETE', 1, CURRENT_TIMESTAMP)", source, d);
                }
            }
        }
        for (int s = 0; s < 14; s++) {
            String code = String.valueOf(1101 + s * 37);
            jdbc.update("INSERT INTO stock_listing (code, name, exchange, seen_date) VALUES (?, ?, 'TWSE', ?)", code,
                    code, calendar.get(0));
            for (int i = 0; i < DAYS; i++) {
                if (s == 3 && i % 17 == 0 && i > 200) {
                    continue; // 偶爾停牌，隔天沒有成交的會是 EXCLUDED／NO_TRADE
                }
                double base = 50 + s * 13;
                double wave = base + base * 0.08 * Math.sin(i / (3.0 + s % 5) + s) + base * 0.03 * Math.cos(i / 2.0 + s);
                BigDecimal close = BigDecimal.valueOf(wave).setScale(2, RoundingMode.HALF_UP);
                BigDecimal open = BigDecimal.valueOf(wave * (1 + 0.01 * Math.sin(i + s))).setScale(2, RoundingMode.HALF_UP);
                BigDecimal high = close.max(open).multiply(BigDecimal.valueOf(1.015)).setScale(2, RoundingMode.HALF_UP);
                BigDecimal low = close.min(open).multiply(BigDecimal.valueOf(0.985)).setScale(2, RoundingMode.HALF_UP);
                long turnover = s == 13 ? 1_000_000L : 2_000_000_000L + s * 1_000_000L; // 最後一檔不符合資格
                jdbc.update("INSERT INTO price_history (code, trade_date, open_price, high_price, low_price, close_price, "
                        + "volume, turnover, fetched_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)", code,
                        calendar.get(i), open, high, low, close, 1000L + i, turnover);
                if ((i + s) % 4 != 0) {
                    long net = (long) (Math.sin(i * 0.7 + s * 1.3) * 3_000_000);
                    jdbc.update("INSERT INTO chip_metric (code, trade_date, foreign_net_shares, institutional_net_shares, "
                            + "fetched_at) VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)", code, calendar.get(i), net / 3, net);
                }
            }
        }
    }

    private static String key(LocalDate date, Direction direction, int rank, String code) {
        return date + " " + direction + " " + rank + " " + code;
    }

    @Test
    void v1TrialMatchesBacktesterTradeByTrade() {
        // 004：最後 180 + 60 個交易日
        TuningSettings settings = new TuningSettings(SIGNAL_DAYS, 20, 0, 0, COST);
        List<LocalDate> window = calendar.subList(DAYS - settings.requiredDays(), DAYS);
        BacktestData data = loader.load(new BacktestCalendar(window, settings), COST, (done, total) -> {
        });
        List<Trade> expected = Backtester.run(data, StrategyParams.V1, BacktestCalendar.Period.FULL).trades();

        // 007：同樣 60 個選股日加上最後的結果日
        LocalDate dataDate = calendar.get(DAYS - 1);
        builder.buildMissing(dataDate, SIGNAL_DAYS + 1, () -> false);
        List<DailySnapshot> days = store.load(calendar.get(DAYS - SIGNAL_DAYS - 1), dataDate);
        assertThat(days).hasSize(SIGNAL_DAYS + 1);
        TrialSpec.ExitRule atr = new TrialSpec.ExitRule(TrialSpec.ExitMode.ATR, new BigDecimal("0.5"));
        TrialSpec v1 = new TrialSpec(100_000_000, StrategyParams.V1, List.of(Direction.LONG, Direction.SHORT),
                TrialSpec.Logic.AND, List.of(), atr, atr, 1, false, false, TrialSpec.Allocation.EQUAL, null, 10, 5,
                false);
        TrialEngine.Outcome outcome = TrialEngine.run(days, new AdjustmentFactors(List.of()), Map.of(), COST, v1,
                () -> false);

        assertThat(expected).hasSizeGreaterThan(100);
        assertThat(expected).anySatisfy(t -> assertThat(t.result().status()).isEqualTo(Trade.Status.EXCLUDED));
        assertThat(expected).anySatisfy(t -> assertThat(t.direction()).isEqualTo(Direction.SHORT));
        List<String> want = new ArrayList<>();
        for (Trade t : expected) {
            Trade.Result r = t.result();
            BigDecimal exit = r.status() == Trade.Status.SUCCESS ? r.target()
                    : r.status() == Trade.Status.FAILED ? r.stop() : r.close();
            String prices = r.status() == Trade.Status.EXCLUDED ? "NO_TRADE"
                    : r.open().stripTrailingZeros().toPlainString() + " " + r.target().toPlainString() + " "
                            + r.stop().toPlainString() + " " + exit.stripTrailingZeros().toPlainString() + " "
                            + r.netReturnPct().toPlainString();
            want.add(key(t.dataDate(), t.direction(), t.rank(), t.code()) + " " + t.shortScore().toPlainString() + " "
                    + t.midScore().toPlainString() + " " + prices);
        }
        List<String> got = new ArrayList<>();
        for (TrialEngine.TradeRecord t : outcome.trades()) {
            String prices = t.status() == TrialEngine.TradeStatus.NO_TRADE ? "NO_TRADE"
                    : t.entryPrice().stripTrailingZeros().toPlainString() + " " + t.targetPrice().toPlainString() + " "
                            + t.stopPrice().toPlainString() + " " + t.exitPrice().stripTrailingZeros().toPlainString()
                            + " " + t.netReturnPct().toPlainString();
            got.add(key(t.dataDate(), t.direction(), t.rank(), t.code()) + " " + t.shortScore().toPlainString() + " "
                    + t.midScore().toPlainString() + " " + prices);
        }
        want.sort(null);
        got.sort(null);
        assertThat(got).containsExactlyElementsOf(want);
    }
}
