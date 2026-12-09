package tw.justin.stockwash.signal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.springframework.stereotype.Component;
import tw.justin.stockwash.persistence.CleanQuote;

/**
 * 自行計算均線交叉、RSI、MACD、布林通道，四個子訊號平均成一個分數。
 * 洗價引擎產出的 CleanQuote 只有單一價格（沒有真正的 OHLC K 棒），
 * 所以把每筆清洗後報價當成收盤價序列來算技術指標，是簡化但堪用的做法。
 *
 * 原本想用 ta4j 函式庫，但 Maven Central 上的 ta4j-core（連舊版號一起）
 * 目前都是用 JDK 25 編譯的 class file，無法在 JDK 17 環境下使用，
 * 所以改成手刻這幾個常用指標，邏輯簡單，也省掉版本相容性風險。
 */
@Component
public class TechnicalIndicatorStrategy implements SignalStrategy {

    private static final int MIN_BARS = 20;

    @Override
    public String name() {
        return "TECHNICAL_INDICATOR";
    }

    @Override
    public SignalResult evaluate(String symbol, List<CleanQuote> history) {
        if (history.size() < MIN_BARS) {
            return new SignalResult(name(), "HOLD", BigDecimal.ZERO,
                    "歷史資料不足（僅 " + history.size() + " 筆，至少需要 " + MIN_BARS + " 筆），暫不判斷");
        }

        double[] closes = history.stream().mapToDouble(q -> q.getPrice().doubleValue()).toArray();
        int lastIndex = closes.length - 1;

        double shortSma = sma(closes, lastIndex, 5);
        double longSma = sma(closes, lastIndex, 20);
        double smaSignal = shortSma > longSma ? 1 : -1;

        double rsiValue = rsi(closes, lastIndex, 14);
        double rsiSignal = rsiValue > 70 ? -1 : rsiValue < 30 ? 1 : 0;

        double[] ema12 = ema(closes, 12);
        double[] ema26 = ema(closes, 26);
        double[] macdLine = new double[closes.length];
        for (int i = 0; i < closes.length; i++) {
            macdLine[i] = ema12[i] - ema26[i];
        }
        double[] macdSignalLine = ema(macdLine, 9);
        double macdSignal = macdLine[lastIndex] > macdSignalLine[lastIndex] ? 1 : -1;

        double stdDev = stdDev(closes, lastIndex, 20, longSma);
        double upper = longSma + 2 * stdDev;
        double lower = longSma - 2 * stdDev;
        double price = closes[lastIndex];
        double bbSignal = price >= upper ? -1 : price <= lower ? 1 : 0;

        double combined = (smaSignal + rsiSignal + macdSignal + bbSignal) / 4.0;
        String signalType = combined > 0.3 ? "BUY" : combined < -0.3 ? "SELL" : "HOLD";

        String rationale = String.format(
                "均線%s、RSI=%.1f(%s)、MACD%s、布林%s",
                smaSignal > 0 ? "多頭排列" : "空頭排列",
                rsiValue,
                rsiSignal > 0 ? "超賣" : rsiSignal < 0 ? "超買" : "中性",
                macdSignal > 0 ? "黃金交叉" : "死亡交叉",
                bbSignal > 0 ? "觸及下緣" : bbSignal < 0 ? "觸及上緣" : "區間內");

        return new SignalResult(name(), signalType,
                BigDecimal.valueOf(combined).setScale(4, RoundingMode.HALF_UP), rationale);
    }

    private double sma(double[] closes, int endIndex, int period) {
        int start = Math.max(0, endIndex - period + 1);
        double sum = 0;
        int count = 0;
        for (int i = start; i <= endIndex; i++) {
            sum += closes[i];
            count++;
        }
        return sum / count;
    }

    private double stdDev(double[] closes, int endIndex, int period, double mean) {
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

    /** Wilder's RSI，用簡單移動平均起手，再逐步套入平滑公式。 */
    private double rsi(double[] closes, int endIndex, int period) {
        int start = Math.max(1, endIndex - period + 1);
        double avgGain = 0;
        double avgLoss = 0;
        int count = 0;
        for (int i = start; i <= endIndex; i++) {
            double change = closes[i] - closes[i - 1];
            if (change > 0) {
                avgGain += change;
            } else {
                avgLoss += -change;
            }
            count++;
        }
        avgGain /= count;
        avgLoss /= count;
        if (avgLoss == 0) {
            return avgGain == 0 ? 50 : 100;
        }
        double rs = avgGain / avgLoss;
        return 100 - (100 / (1 + rs));
    }

    /** 標準 EMA，第一個值用序列第一筆價格起手。 */
    private double[] ema(double[] values, int period) {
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
