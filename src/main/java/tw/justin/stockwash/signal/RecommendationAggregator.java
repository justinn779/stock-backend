package tw.justin.stockwash.signal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 把技術指標、量化評分兩個方向性策略依權重合成一個分數決定買賣建議，
 * 再用多來源異常偵測的結果打折最終信心分數（異常時代表這筆報價本身不太可信）。
 */
@Component
public class RecommendationAggregator {

    private static final BigDecimal TECHNICAL_WEIGHT = BigDecimal.valueOf(0.6);
    private static final BigDecimal QUANT_WEIGHT = BigDecimal.valueOf(0.4);
    private static final BigDecimal ANOMALY_PENALTY = BigDecimal.valueOf(0.5);
    private static final BigDecimal BUY_THRESHOLD = BigDecimal.valueOf(0.3);
    private static final BigDecimal SELL_THRESHOLD = BigDecimal.valueOf(-0.3);

    public AggregatedRecommendation aggregate(SignalResult technical, SignalResult quant, SignalResult anomaly) {
        BigDecimal combinedScore = technical.score().multiply(TECHNICAL_WEIGHT)
                .add(quant.score().multiply(QUANT_WEIGHT))
                .setScale(4, RoundingMode.HALF_UP);

        String action = combinedScore.compareTo(BUY_THRESHOLD) > 0 ? "BUY"
                : combinedScore.compareTo(SELL_THRESHOLD) < 0 ? "SELL"
                : "HOLD";

        BigDecimal confidence = combinedScore.abs().min(BigDecimal.ONE);
        if ("WARNING".equals(anomaly.signalType())) {
            confidence = confidence.multiply(ANOMALY_PENALTY);
        }
        confidence = confidence.setScale(4, RoundingMode.HALF_UP);

        return new AggregatedRecommendation(action, confidence, combinedScore,
                List.of(technical, quant, anomaly));
    }
}
