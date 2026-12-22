package tw.justin.stockwash.quote;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** 讀取當下的報價，漲跌和狀態都已算好。自選股、個股標題和智慧單都用這一份。 */
public record QuoteView(String market, String code, BigDecimal price, BigDecimal change, BigDecimal changePct,
        BigDecimal reference, ReferenceType referenceType, LocalDate tradeDate, Instant tradeTime, Instant fetchedAt,
        QuoteOrigin source, QuoteOrigin checkSource, BigDecimal deviationPct, QuoteStatus status) {
}
