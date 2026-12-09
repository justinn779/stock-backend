package tw.justin.stockwash.scoring;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 某個時間週期（短/中/長期）的綜合評分：四個構面依該週期的權重加權平均後的結果。
 * weights 是四個構面（technical/chip/fundamental/macro）各自的權重，前端用來顯示「計算方式」說明，
 * 直接從後端回傳避免前端另外複製一份權重表、兩邊容易對不上。
 */
public record HorizonScore(String horizon, BigDecimal score, String action, List<DimensionScore> dimensions,
        Map<String, BigDecimal> weights) {
}
