package tw.justin.stockwash.signal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.springframework.stereotype.Component;
import tw.justin.stockwash.persistence.CleanQuote;

/**
 * 簡單統計模型：動能（近期漲跌幅）+ 均值回歸（z-score）各算一個分數後平均。
 * 之後要換更複雜的模型，只要維持 SignalStrategy 介面不變即可替換。
 */
@Component
public class QuantScoringStrategy implements SignalStrategy {

    private static final int MIN_BARS = 10;
    private static final int MOMENTUM_LOOKBACK = 10;

    @Override
    public String name() {
        return "QUANT_SCORING";
    }

    @Override
    public SignalResult evaluate(String symbol, List<CleanQuote> history) {
        if (history.size() < MIN_BARS) {
            return new SignalResult(name(), "HOLD", BigDecimal.ZERO,
                    "歷史資料不足（僅 " + history.size() + " 筆），暫不判斷");
        }

        List<Double> prices = history.stream().map(q -> q.getPrice().doubleValue()).toList();
        double latest = prices.get(prices.size() - 1);
        double lookbackStart = prices.get(Math.max(0, prices.size() - MOMENTUM_LOOKBACK));
        double momentumPct = lookbackStart == 0 ? 0 : (latest - lookbackStart) / lookbackStart * 100;
        double momentumScore = clamp(momentumPct / 5.0, -1, 1);

        double mean = prices.stream().mapToDouble(Double::doubleValue).average().orElse(latest);
        double variance = prices.stream().mapToDouble(p -> Math.pow(p - mean, 2)).average().orElse(0);
        double stdDev = Math.sqrt(variance);
        double zScore = stdDev == 0 ? 0 : (latest - mean) / stdDev;
        double reversionScore = clamp(-zScore / 3.0, -1, 1);

        double combined = (momentumScore + reversionScore) / 2.0;
        String signalType = combined > 0.3 ? "BUY" : combined < -0.3 ? "SELL" : "HOLD";

        String rationale = String.format("動能 %.2f%%（score=%.2f）、z-score=%.2f（均值回歸 score=%.2f）",
                momentumPct, momentumScore, zScore, reversionScore);

        return new SignalResult(name(), signalType,
                BigDecimal.valueOf(combined).setScale(4, RoundingMode.HALF_UP), rationale);
    }

    private double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
