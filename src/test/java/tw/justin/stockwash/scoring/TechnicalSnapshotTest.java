package tw.justin.stockwash.scoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.price.PriceHistoryDto;

/** 「只算最後一天」的結果，要和線圖用的逐日序列完全相同。 */
class TechnicalSnapshotTest {

    @Test
    void equalsLastBarOfTheFullSeries() {
        for (int i = 0; i < ScoringBaselineTest.CASES; i++) {
            List<PriceHistory> rows = new ArrayList<>(ScoringBaselineTest.input(i).prices());
            if (rows.isEmpty()) {
                continue;
            }
            Collections.reverse(rows);
            List<PriceHistoryDto> series = PriceHistoryDto.fromSeries(rows);
            PriceHistoryDto last = series.get(series.size() - 1);

            // 前後放無關的數字，確認只使用指定的範圍
            double[] closes = new double[rows.size() + 7];
            java.util.Arrays.fill(closes, 9999);
            for (int d = 0; d < rows.size(); d++) {
                closes[d + 3] = rows.get(d).getClosePrice().doubleValue();
            }
            TechnicalSnapshot actual = TechnicalSnapshot.of(closes, 3, 3 + rows.size());

            assertThat(new double[] { actual.ma5(), actual.ma20(), actual.rsi14(), actual.macdHist(),
                    actual.bbUpper(), actual.bbLower(), actual.ma20Before60Days() }).as("第 %d 組", i)
                    .containsExactly(value(last.ma5()), value(last.ma20()), value(last.rsi14()),
                            value(last.macdHist()), value(last.bbUpper()), value(last.bbLower()),
                            series.size() > 60 ? value(series.get(series.size() - 61).ma20()) : Double.NaN);
        }
    }

    private static double value(BigDecimal value) {
        return value == null ? Double.NaN : value.doubleValue();
    }
}
