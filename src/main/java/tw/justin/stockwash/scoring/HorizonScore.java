package tw.justin.stockwash.scoring;

import java.math.BigDecimal;
import java.util.List;

/**
 * 某個時間週期（短/中/長期）的綜合評分：四個構面依該週期的權重加權平均後的結果。
 */
public record HorizonScore(String horizon, BigDecimal score, String action, List<DimensionScore> dimensions) {
}
