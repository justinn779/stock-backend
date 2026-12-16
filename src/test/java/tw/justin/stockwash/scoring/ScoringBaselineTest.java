package tw.justin.stockwash.scoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.PriceHistory;

/**
 * 004 把評分參數化之前，用當時的程式（0e1aa14）對 1,000 組固定輸入產生的結果。
 * v1 的分數和理由必須永遠和它逐字相同；不可以為了讓測試通過而重新產生。
 */
class ScoringBaselineTest {

    private static final Path BASELINE = Path.of("src/test/resources/scoring/baseline-v1.csv");
    static final int CASES = 1000;

    private final ScoringService service = new ScoringService(null, null, null, null, null, null, null);

    @Test
    void v1GivesExactlyTheSameScoresAndRationalesAsBefore() throws Exception {
        List<String> actual = new ArrayList<>();
        for (int i = 0; i < CASES; i++) {
            actual.add(describe(i, service.scoreTw(input(i))));
        }
        if (Boolean.getBoolean("baseline.write")) {
            Files.createDirectories(BASELINE.getParent());
            Files.write(BASELINE, actual);
        }
        assertThat(actual).containsExactlyElementsOf(Files.readAllLines(BASELINE));
    }

    /** 編號、三個期間的分數、短期技術面的分數與理由，最後是整份回應（含所有理由與權重）的檢查碼。 */
    private static String describe(int i, StandardScoreDto dto) {
        CRC32 crc = new CRC32();
        crc.update(dto.toString().getBytes(StandardCharsets.UTF_8));
        DimensionScore technical = dto.horizons().get(0).dimensions().get(0);
        return i + "," + dto.horizons().get(0).score() + "," + dto.horizons().get(1).score() + ","
                + dto.horizons().get(2).score() + "," + technical.score() + "," + technical.rationale() + ","
                + Long.toHexString(crc.getValue());
    }

    /** 輪流涵蓋：天數不足缺少子訊號、沒有漲跌、RSI 剛好 30 或 70、收盤等於 MA5，其餘是隨機走勢。 */
    static TwScoringInput input(int i) {
        Random random = new Random(i);
        LocalDate date = LocalDate.of(2026, 12, 14);
        int size = switch (i % 5) {
            case 0 -> random.nextInt(25); // 0～24 天，會缺少 RSI、MA5 或 MA20
            case 1 -> 60 + random.nextInt(10);
            default -> 180;
        };
        List<BigDecimal> closes = closes(i, size, random); // 舊到新
        List<PriceHistory> prices = new ArrayList<>();
        for (int d = size - 1; d >= 0; d--) {
            BigDecimal close = closes.get(d);
            prices.add(new PriceHistory("2330", date.minusDays(size - 1 - d), close, close, close, close, 1L,
                    Instant.EPOCH));
        }
        List<ChipMetric> chips = new ArrayList<>();
        int chipDays = random.nextInt(31);
        for (int d = 0; d < chipDays; d++) {
            Long net = random.nextInt(8) == 0 ? null : (long) (random.nextInt(5) - 2) * 1000;
            Long margin = random.nextInt(8) == 0 ? null : (long) random.nextInt(2001) - 1000;
            chips.add(new ChipMetric("2330", date.minusDays(d), null, null, null, net, null, margin, null, null,
                    Instant.EPOCH));
        }
        List<FundamentalMetric> fundamentals = random.nextInt(4) == 0 ? List.of()
                : List.of(new FundamentalMetric("2330", date, decimal(5 + random.nextDouble() * 30, 2),
                        decimal(random.nextDouble() * 8, 2), null, "11511", 1L, null,
                        decimal(random.nextDouble() * 80 - 40, 4), Instant.EPOCH));
        List<MacroIndicator> macros = random.nextInt(4) == 0 ? List.of()
                : List.of(macro("2026-10", 9 + random.nextInt(37)), macro("2026-09", 9 + random.nextInt(37)));
        return new TwScoringInput("2330", prices, chips, fundamentals, macros);
    }

    private static List<BigDecimal> closes(int i, int size, Random random) {
        List<BigDecimal> closes = new ArrayList<>();
        double price = 10 + random.nextDouble() * 500;
        int up = i % 20 == 3 ? 7 : 3; // 最後 14 天漲 7 跌 3 就是 RSI 70，反過來是 30
        for (int d = 0; d < size; d++) {
            int fromEnd = size - 1 - d;
            if (i % 10 == 2) {
                closes.add(decimal(price, 2)); // 沒有漲跌：收盤等於 MA5、MA20，MACD 是 0
            } else if (i % 10 == 3) {
                int step = fromEnd >= 14 || fromEnd < 4 ? 0 : fromEnd - 4 < up ? 1 : -1;
                price += step;
                closes.add(decimal(price, 2));
            } else if (i % 10 == 4 && fromEnd < 5) {
                closes.add(closes.get(size - 6).add(new BigDecimal(new String[] { "0", "1", "-1", "2", "-2" }[fromEnd])));
            } else {
                price = Math.max(1, price * (1 + random.nextGaussian() * 0.02));
                closes.add(decimal(price, 2));
            }
        }
        return closes;
    }

    private static MacroIndicator macro(String yearMonth, int score) {
        return new MacroIndicator(yearMonth, null, null, null, score, score < 17 ? "藍" : "綠", Instant.EPOCH);
    }

    private static BigDecimal decimal(double value, int scale) {
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP);
    }
}
