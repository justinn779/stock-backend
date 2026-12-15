package tw.justin.stockwash.screener;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.scoring.DimensionScore;

class ScreenerNotifierTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 14);
    private static final ScreenerStore.Day LIST = new ScreenerStore.Day(DAY, "v1", 1090, 898, 400, Instant.EPOCH,
            "PENDING");

    private static ScreenerStore.Prediction prediction(Direction direction, int rank, String code, String rationale) {
        return new ScreenerStore.Prediction(rank, DAY, direction, rank, code, "名稱" + code, Exchange.TWSE, "v1",
                new BigDecimal("100.0000"), new BigDecimal(direction.isLong() ? "0.5000" : "-0.5000"), BigDecimal.ZERO,
                List.of(new DimensionScore("TECHNICAL", BigDecimal.ONE, rationale)), new BigDecimal("1.234567890123"),
                null, null);
    }

    @Test
    void emptyListsStillSayDateAndDisclaimer() {
        assertThat(ScreenerNotifier.compose(LIST, List.of(), null, List.of(), null)).isEqualTo("""
                【今日訊號】資料日期 2026-12-14
                掃描 1988 檔（上市 1090、上櫃 898），符合條件 400 檔

                ▲ 偏多
                今日沒有符合條件的標的

                ▼ 偏空
                今日沒有符合條件的標的

                依公開資料計算的訊號，不是獲利保證或投資建議""");
    }

    @Test
    void longReasonsAreShortenedButStocksAndDisclaimerStay() {
        List<ScreenerStore.Prediction> today = new ArrayList<>();
        for (Direction direction : Direction.values()) {
            for (int rank = 1; rank <= 5; rank++) {
                today.add(prediction(direction, rank, (direction.isLong() ? "100" : "200") + rank, "理".repeat(900)));
            }
        }
        String text = ScreenerNotifier.compose(LIST, today, LocalDate.of(2026, 12, 11), today, "⚠ 警告");
        assertThat(text.length()).isLessThanOrEqualTo(ScreenerNotifier.MAX_LENGTH);
        assertThat(today).allSatisfy(p -> assertThat(text).contains(p.rank() + ". " + p.code()));
        assertThat(text).contains("【前次預測結果】資料日期 2026-12-11", "等待結果", "⚠ 警告", "預計 -1.23%", "…")
                .endsWith(ScreenerTexts.DISCLAIMER);
    }
}
