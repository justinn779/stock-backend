package tw.justin.stockwash.price;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import tw.justin.stockwash.persistence.PriceHistory;

/**
 * 個股單日 OHLC + 技術指標序列值，供前端畫 K 線圖與疊加指標。
 * 指標計算方式與 {@link tw.justin.stockwash.signal.TechnicalIndicatorStrategy} 一致（簡化版 MA/RSI/MACD/布林），
 * 差別是這裡要產出「每一天」的指標值序列，而不是只算最後一天的組合訊號分數。
 */
public record PriceHistoryDto(
        String code,
        LocalDate tradeDate,
        BigDecimal open,
        BigDecimal high,
        BigDecimal low,
        BigDecimal close,
        Long volume,
        BigDecimal ma5,
        BigDecimal ma10,
        BigDecimal ma20,
        BigDecimal rsi14,
        BigDecimal macd,
        BigDecimal macdSignal,
        BigDecimal macdHist,
        BigDecimal bbUpper,
        BigDecimal bbMiddle,
        BigDecimal bbLower) {

    /** history 必須已按 tradeDate 由舊到新排序。 */
    public static List<PriceHistoryDto> fromSeries(List<PriceHistory> history) {
        int n = history.size();
        double[] closes = new double[n];
        for (int i = 0; i < n; i++) {
            closes[i] = history.get(i).getClosePrice().doubleValue();
        }

        double[] ma5 = sma(closes, 5);
        double[] ma10 = sma(closes, 10);
        double[] ma20 = sma(closes, 20);
        double[] rsi14 = rsi(closes, 14);
        double[] ema12 = ema(closes, 12);
        double[] ema26 = ema(closes, 26);
        double[] macdLine = new double[n];
        for (int i = 0; i < n; i++) {
            macdLine[i] = ema12[i] - ema26[i];
        }
        double[] macdSignalLine = ema(macdLine, 9);
        double[] bbUpper = new double[n];
        double[] bbLower = new double[n];
        for (int i = 0; i < n; i++) {
            if (Double.isNaN(ma20[i])) {
                bbUpper[i] = Double.NaN;
                bbLower[i] = Double.NaN;
                continue;
            }
            double sd = stdDev(closes, i, 20, ma20[i]);
            bbUpper[i] = ma20[i] + 2 * sd;
            bbLower[i] = ma20[i] - 2 * sd;
        }

        List<PriceHistoryDto> result = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            PriceHistory row = history.get(i);
            result.add(new PriceHistoryDto(
                    row.getCode(),
                    row.getTradeDate(),
                    row.getOpenPrice(),
                    row.getHighPrice(),
                    row.getLowPrice(),
                    row.getClosePrice(),
                    row.getVolume(),
                    toDecimal(ma5[i]),
                    toDecimal(ma10[i]),
                    toDecimal(ma20[i]),
                    toDecimal(rsi14[i]),
                    toDecimal(macdLine[i]),
                    toDecimal(macdSignalLine[i]),
                    toDecimal(macdLine[i] - macdSignalLine[i]),
                    toDecimal(bbUpper[i]),
                    toDecimal(ma20[i]),
                    toDecimal(bbLower[i])));
        }
        return result;
    }

    private static BigDecimal toDecimal(double value) {
        if (Double.isNaN(value)) {
            return null;
        }
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP);
    }

    private static double[] sma(double[] closes, int period) {
        double[] result = new double[closes.length];
        double sum = 0;
        for (int i = 0; i < closes.length; i++) {
            sum += closes[i];
            if (i >= period) {
                sum -= closes[i - period];
            }
            result[i] = i >= period - 1 ? sum / period : Double.NaN;
        }
        return result;
    }

    private static double stdDev(double[] closes, int endIndex, int period, double mean) {
        int start = Math.max(0, endIndex - period + 1);
        double sumSq = 0;
        int count = 0;
        for (int i = start; i <= endIndex; i++) {
            double diff = closes[i] - mean;
            sumSq += diff * diff;
            count++;
        }
        return Math.sqrt(sumSq / count);
    }

    /** Wilder's RSI，用簡單移動平均起手，每一天用當天往前 period 筆漲跌幅重新計算一次。 */
    private static double[] rsi(double[] closes, int period) {
        double[] result = new double[closes.length];
        for (int i = 0; i < closes.length; i++) {
            if (i < period) {
                result[i] = Double.NaN;
                continue;
            }
            double avgGain = 0;
            double avgLoss = 0;
            for (int j = i - period + 1; j <= i; j++) {
                double change = closes[j] - closes[j - 1];
                if (change > 0) {
                    avgGain += change;
                } else {
                    avgLoss += -change;
                }
            }
            avgGain /= period;
            avgLoss /= period;
            if (avgLoss == 0) {
                result[i] = avgGain == 0 ? 50 : 100;
            } else {
                double rs = avgGain / avgLoss;
                result[i] = 100 - (100 / (1 + rs));
            }
        }
        return result;
    }

    /** 標準 EMA，序列第一筆直接當起始值。 */
    private static double[] ema(double[] values, int period) {
        double[] result = new double[values.length];
        if (values.length == 0) {
            return result;
        }
        double multiplier = 2.0 / (period + 1);
        result[0] = values[0];
        for (int i = 1; i < values.length; i++) {
            result[i] = (values[i] - result[i - 1]) * multiplier + result[i - 1];
        }
        return result;
    }
}
