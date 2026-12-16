package tw.justin.stockwash.scoring;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 評分用到的技術指標，只算最後一天。缺少的指標是 NaN。
 *
 * 公式、運算順序和 {@link tw.justin.stockwash.price.PriceHistoryDto} 相同，也一樣先四捨五入到 4 位才比大小，
 * 否則剛好在邊界的分數會不同。分開寫是因為回測要算十幾萬次，逐日產生整個序列太慢。
 */
public record TechnicalSnapshot(int days, double close, double ma5, double ma20, double ma20Before60Days, double rsi14,
        double macdHist, double bbUpper, double bbLower, double minClose, double maxClose) {

    /** 資料不足，沒有這個子訊號。 */
    public static final int NONE = 2;

    private static final int RSI_DAYS = 14;
    private static final int LONG_LOOKBACK = 60;

    /** @param closes 由舊到新，只使用 from（含）到 to（不含），至少一筆 */
    public static TechnicalSnapshot of(double[] closes, int from, int to) {
        int last = to - 1;
        double sum5 = 0;
        double sum20 = 0;
        double ma20Before = Double.NaN;
        double ema12 = closes[from];
        double ema26 = closes[from];
        double signal = 0;
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (int i = from; i < to; i++) {
            double close = closes[i];
            min = Math.min(min, close);
            max = Math.max(max, close);
            sum5 += close;
            sum20 += close;
            if (i >= from + 5) {
                sum5 -= closes[i - 5];
            }
            if (i >= from + 20) {
                sum20 -= closes[i - 20];
            }
            if (i == last - LONG_LOOKBACK && i >= from + 19) {
                ma20Before = sum20 / 20;
            }
            if (i > from) {
                ema12 = (close - ema12) * (2.0 / 13) + ema12;
                ema26 = (close - ema26) * (2.0 / 27) + ema26;
                signal = (ema12 - ema26 - signal) * (2.0 / 10) + signal;
            }
        }
        int days = to - from;
        double ma20 = days >= 20 ? sum20 / 20 : Double.NaN;
        double deviation = days >= 20 ? standardDeviation(closes, last, ma20) : Double.NaN;
        return new TechnicalSnapshot(days, closes[last], round(days >= 5 ? sum5 / 5 : Double.NaN), round(ma20),
                round(ma20Before), round(days > RSI_DAYS ? rsi(closes, last) : Double.NaN),
                round(ema12 - ema26 - signal), round(ma20 + 2 * deviation), round(ma20 - 2 * deviation), min, max);
    }

    private static double standardDeviation(double[] closes, int last, double mean) {
        double sum = 0;
        for (int i = last - 19; i <= last; i++) {
            double diff = closes[i] - mean;
            sum += diff * diff;
        }
        return Math.sqrt(sum / 20);
    }

    private static double rsi(double[] closes, int last) {
        double gain = 0;
        double loss = 0;
        for (int i = last - RSI_DAYS + 1; i <= last; i++) {
            double change = closes[i] - closes[i - 1];
            if (change > 0) {
                gain += change;
            } else {
                loss += -change;
            }
        }
        gain /= RSI_DAYS;
        loss /= RSI_DAYS;
        if (loss == 0) {
            return gain == 0 ? 50 : 100;
        }
        return 100 - (100 / (1 + gain / loss));
    }

    private static double round(double value) {
        return Double.isNaN(value) ? value
                : BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    // ---------------------------------------------------------------- 短期子訊號 ----

    public int rsiSignal() {
        return Double.isNaN(rsi14) ? NONE : rsi14 > 70 ? -1 : rsi14 < 30 ? 1 : 0;
    }

    public int macdSignal() {
        return macdHist > 0 ? 1 : -1;
    }

    public int ma5Signal() {
        return Double.isNaN(ma5) ? NONE : close > ma5 ? 1 : -1;
    }

    // ---------------------------------------------------------------- 中期子訊號 ----

    public int trendSignal() {
        return Double.isNaN(ma20) ? NONE : ma5 > ma20 ? 1 : -1;
    }

    public int ma20Signal() {
        return Double.isNaN(ma20) ? NONE : close > ma20 ? 1 : -1;
    }

    public int bollingerSignal() {
        return Double.isNaN(ma20) ? NONE : close >= bbUpper ? -1 : close <= bbLower ? 1 : 0;
    }
}
