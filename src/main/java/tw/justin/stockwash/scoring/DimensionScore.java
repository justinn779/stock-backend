package tw.justin.stockwash.scoring;

import java.math.BigDecimal;

/**
 * 單一構面（技術/籌碼/基本面/總經）在某個時間週期下的分數。
 * score 範圍 -1（偏空）到 +1（偏多），資料不足時固定給 0 並在 rationale 說明原因。
 */
public record DimensionScore(String dimension, BigDecimal score, String rationale) {
}
