package tw.justin.stockwash.signal;

import java.math.BigDecimal;
import java.util.List;

public record AggregatedRecommendation(String action, BigDecimal confidence, BigDecimal combinedScore,
        List<SignalResult> signals) {
}
