package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeRecord;

/** back.md「一定要有的單元測試」：同一天、同一組參數，今天的選股和試算那一天的名單相同（BE11）。 */
class PicksSelectionTest {

    private static final LocalDate D0 = LocalDate.of(2026, 6, 1);
    private static final int DAYS = 8;
    private static final int STOCKS = 40;

    /** 子訊號、分數、法人比例、RSI 都依代號與日期變化，讓每天的名單和名次不同。 */
    static List<DailySnapshot> days() {
        List<DailySnapshot> days = new ArrayList<>();
        for (int d = 0; d < DAYS; d++) {
            List<DailySnapshot.Stock> stocks = new ArrayList<>();
            List<DailySnapshot.Bar> bars = new ArrayList<>();
            for (int i = 0; i < STOCKS; i++) {
                String code = String.valueOf(1100 + i);
                double[] values = DailySnapshot.noValues();
                values[SnapshotValue.RSI14.ordinal()] = (i * 13 + d * 7) % 100;
                values[SnapshotValue.PREV_CLOSE.ordinal()] = 50 + i;
                stocks.add(new DailySnapshot.Stock(code, (i + d) % 9 != 0, sig(i * 3 + d), sig(i * 5 + d * 2),
                        sig(i + d * 3), sig(i * 7 + d), new BigDecimal((i * 11 + d) % 21 - 10).movePointLeft(1)
                                .setScale(4), new BigDecimal((i * 17 + d * 5) % 31).movePointLeft(3).setScale(10),
                        new BigDecimal("2.000000000000"), values));
                if ((i + d) % 11 != 3) { // 偶爾停牌
                    BigDecimal p = BigDecimal.valueOf(50 + i + d).setScale(4);
                    bars.add(new DailySnapshot.Bar(code, p, p.add(BigDecimal.ONE), p.subtract(BigDecimal.ONE), p));
                }
            }
            days.add(new DailySnapshot(D0.plusDays(d), stocks, bars));
        }
        return days;
    }

    private static int sig(int n) {
        return n % 3 - 1;
    }

    private static TrialSpec spec(String direction, String conditions) {
        String exit = "{\"takeProfit\":null,\"stopLoss\":null,\"maxHoldingDays\":1,\"scoreWeakens\":false,"
                + "\"conditionsFail\":false}";
        String allocation = "{\"mode\":\"EQUAL\",\"amountPerStock\":null,\"maxPositions\":20}";
        String score = "{\"rsiWeight\":3,\"macdWeight\":1,\"ma5Weight\":2,\"technicalWeight\":0.4,\"entryThreshold\":0.1}";
        return TrialInput.parseTrial(TrialInputTest.body("100000000", score, direction, conditions, exit, allocation,
                ",\"picksPerDirection\":4,\"skipLimitLocked\":false"));
    }

    @Test
    void picksOfADayEqualTheTrialsListForThatDay() {
        List<DailySnapshot> days = days();
        AdjustmentFactors factors = new AdjustmentFactors(List.of());
        for (TrialSpec spec : List.of(spec("BOTH", TrialInputTest.NO_CONDITIONS),
                spec("LONG", "{\"logic\":\"AND\",\"items\":[{\"indicatorKey\":\"RSI14\",\"operator\":\"GT\",\"value\":30}]}"),
                spec("SHORT", "{\"logic\":\"OR\",\"items\":[{\"indicatorKey\":\"RSI14\",\"operator\":\"LTE\",\"value\":20},"
                        + "{\"indicatorKey\":\"PRICE_LAST\",\"operator\":\"GT\",\"value\":80}]}"))) {
            TrialEngine.Outcome outcome = TrialEngine.run(days, factors, Map.of(), new BigDecimal("0.585"), spec,
                    () -> false);
            int nonEmpty = 0;
            for (int d = 0; d < DAYS - 1; d++) { // 最後一天的選股不會進入試算
                LocalDate date = D0.plusDays(d);
                List<String> fromTrial = outcome.trades().stream().filter(t -> t.dataDate().equals(date))
                        .sorted((a, b) -> a.rank() != b.rank() ? Integer.compare(a.rank(), b.rank())
                                : a.direction().compareTo(b.direction()))
                        .map(PicksSelectionTest::key).toList();
                List<String> picks = TrialEngine.selectOn(days.get(d), factors, spec).stream()
                        .map(s -> s.direction() + "#" + s.rank() + " " + s.stock().code() + " " + s.shortScore())
                        .toList();
                assertThat(picks).as("第 %d 天", d).isEqualTo(fromTrial);
                nonEmpty += picks.isEmpty() ? 0 : 1;
            }
            assertThat(nonEmpty).as("測試資料每天都要選得到股票").isEqualTo(DAYS - 1);
        }
    }

    private static String key(TradeRecord t) {
        return t.direction() + "#" + t.rank() + " " + t.code() + " " + t.shortScore();
    }
}
