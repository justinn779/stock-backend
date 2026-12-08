package tw.justin.stockwash.ingestion;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 單一資料來源回報的原始報價，尚未經過洗價引擎處理。
 */
public record RawQuoteDto(
        String symbol,
        String market,
        String source,
        BigDecimal price,
        BigDecimal bid,
        BigDecimal ask,
        Long volume,
        Instant sourceTimestamp) {
}
