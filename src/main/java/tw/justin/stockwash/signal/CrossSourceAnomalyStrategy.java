package tw.justin.stockwash.signal;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Component;
import tw.justin.stockwash.persistence.CleanQuote;

/**
 * 不判斷買賣方向，只檢查洗價引擎算出的多來源價差/來源數，
 * 用來警示「這筆報價本身可能不可靠」，給彙總器拿去打折最終信心分數。
 */
@Component
public class CrossSourceAnomalyStrategy implements SignalStrategy {

    private static final BigDecimal WARNING_DEVIATION_PCT = BigDecimal.valueOf(2);

    @Override
    public String name() {
        return "CROSS_SOURCE_ANOMALY";
    }

    @Override
    public SignalResult evaluate(String symbol, List<CleanQuote> history) {
        if (history.isEmpty()) {
            return new SignalResult(name(), "UNKNOWN", BigDecimal.ZERO, "沒有清洗後報價可供檢查");
        }
        CleanQuote latest = history.get(history.size() - 1);
        BigDecimal deviation = latest.getMaxDeviationPct() == null ? BigDecimal.ZERO : latest.getMaxDeviationPct();
        int sourceCount = latest.getSourceCount() == null ? 0 : latest.getSourceCount();

        if (sourceCount < 2) {
            return new SignalResult(name(), "WARNING", BigDecimal.ZERO,
                    "只有 " + sourceCount + " 個來源，無法交叉驗證");
        }
        if (deviation.compareTo(WARNING_DEVIATION_PCT) > 0) {
            return new SignalResult(name(), "WARNING", BigDecimal.ZERO,
                    String.format("來源間價差達 %.2f%%，報價可能不穩定", deviation));
        }
        return new SignalResult(name(), "OK", BigDecimal.ZERO,
                String.format("%d 個來源一致，最大價差 %.2f%%", sourceCount, deviation));
    }
}
