package tw.justin.stockwash.scoring;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import tw.justin.stockwash.persistence.ChipMetric;

/** 分數的算法，不含說明文字。每日選股、評分面板和回測都用這一份，避免各算各的。 */
public final class ScoreFormula {

    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(4);

    private static final int CHIP_MID_DAYS = 5;

    /** 四個面向的權重，合計是 1。 */
    public record Weights(BigDecimal technical, BigDecimal chip, BigDecimal fundamental, BigDecimal macro) {

        static Weights of(double technical, double chip, double fundamental, double macro) {
            return new Weights(BigDecimal.valueOf(technical), BigDecimal.valueOf(chip),
                    BigDecimal.valueOf(fundamental), BigDecimal.valueOf(macro));
        }
    }

    public static final Weights MID = Weights.of(0.30, 0.30, 0.20, 0.20);
    static final Weights LONG = Weights.of(0.15, 0.10, 0.40, 0.35);

    private ScoreFormula() {
    }

    public static Weights shortWeights(StrategyParams params) {
        return new Weights(params.technicalWeight(), params.chipWeight(), BigDecimal.valueOf(0.05),
                BigDecimal.valueOf(0.15));
    }

    public static BigDecimal combine(Weights weights, BigDecimal technical, BigDecimal chip, BigDecimal fundamental,
            BigDecimal macro) {
        return technical.multiply(weights.technical())
                .add(chip.multiply(weights.chip()))
                .add(fundamental.multiply(weights.fundamental()))
                .add(macro.multiply(weights.macro()))
                .setScale(4, RoundingMode.HALF_UP);
    }

    // ---------------------------------------------------------------- 技術面 ----

    /** 有資料的子訊號的加權平均；沒有可用的子訊號時為 0。 */
    public static double shortTechnical(int rsi, int macd, int ma5, StrategyParams params) {
        int[] signals = { rsi, macd, ma5 };
        int[] weights = { params.rsiWeight(), params.macdWeight(), params.ma5Weight() };
        int sum = 0;
        int total = 0;
        for (int i = 0; i < signals.length; i++) {
            if (signals[i] != TechnicalSnapshot.NONE) {
                sum += signals[i] * weights[i];
                total += weights[i];
            }
        }
        return total == 0 ? 0 : (double) sum / total;
    }

    /** 有資料的子訊號的簡單平均。 */
    public static double average(int... signals) {
        int sum = 0;
        int count = 0;
        for (int signal : signals) {
            if (signal != TechnicalSnapshot.NONE) {
                sum += signal;
                count++;
            }
        }
        return count == 0 ? 0 : (double) sum / count;
    }

    public static double midTechnical(TechnicalSnapshot snapshot) {
        return average(snapshot.trendSignal(), snapshot.ma20Signal(), snapshot.bollingerSignal());
    }

    /** 長期：MA20 較 60 個交易日前的斜率，加上近期區間的位階（高於 80% 為 −1、低於 20% 為 1）。 */
    public static int longSlope(TechnicalSnapshot snapshot) {
        return Double.isNaN(snapshot.ma20Before60Days()) ? TechnicalSnapshot.NONE
                : snapshot.ma20() > snapshot.ma20Before60Days() ? 1 : -1;
    }

    /** @return 位階 0～1，區間為 0 時是 NaN */
    public static double longPosition(TechnicalSnapshot snapshot) {
        double range = snapshot.maxClose() - snapshot.minClose();
        return range > 0 ? (snapshot.close() - snapshot.minClose()) / range : Double.NaN;
    }

    public static int longLevel(TechnicalSnapshot snapshot) {
        double position = longPosition(snapshot);
        return Double.isNaN(position) ? TechnicalSnapshot.NONE : position > 0.8 ? -1 : position < 0.2 ? 1 : 0;
    }

    public static double longTechnical(TechnicalSnapshot snapshot) {
        return average(longSlope(snapshot), longLevel(snapshot));
    }

    // ---------------------------------------------------------------- 籌碼面 ----

    /** 最新一筆三大法人合計的方向，沒有資料是 0。 */
    public static double shortChip(List<ChipMetric> newestFirst) {
        Long latest = newestFirst.isEmpty() ? null : newestFirst.get(0).getInstitutionalNetShares();
        return latest == null ? 0 : Math.signum(latest);
    }

    static int chipMidCount(List<ChipMetric> newestFirst) {
        return (int) newestFirst.stream().limit(CHIP_MID_DAYS).filter(row -> row.getInstitutionalNetShares() != null)
                .count();
    }

    /** 最近 5 筆三大法人方向的平均，沒有資料的日子不算。 */
    public static double midChip(List<ChipMetric> newestFirst) {
        double sum = 0;
        int count = 0;
        for (int i = 0; i < Math.min(CHIP_MID_DAYS, newestFirst.size()); i++) {
            Long net = newestFirst.get(i).getInstitutionalNetShares();
            if (net != null) {
                sum += Math.signum(net);
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    /** 每個面向的分數都先四捨五入到 4 位才合成。 */
    public static BigDecimal round(double score) {
        return BigDecimal.valueOf(score).setScale(4, RoundingMode.HALF_UP);
    }
}
