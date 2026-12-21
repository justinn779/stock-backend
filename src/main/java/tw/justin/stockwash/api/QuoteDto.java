package tw.justin.stockwash.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.quote.QuoteOrigin;
import tw.justin.stockwash.quote.QuoteStatus;
import tw.justin.stockwash.quote.QuoteView;
import tw.justin.stockwash.quote.ReferenceType;
import tw.justin.stockwash.screener.ScreenerDtos;

/** 即時報價，欄位定義見 stock-spec 的 api.md。沒有值的欄位也會出現，值是 null。 */
public record QuoteDto(String symbol, String market, String nameZh, String nameEn, BigDecimal price,
        BigDecimal change, BigDecimal changePct, BigDecimal referencePrice, ReferenceType referenceType,
        LocalDate tradeDate, String ts, String fetchedAt, QuoteOrigin source, QuoteOrigin checkSource,
        BigDecimal deviationPct, QuoteStatus status) {

    static QuoteDto from(TrackedSymbol symbol, QuoteView q) {
        return new QuoteDto(symbol.getCode(), symbol.getMarket(), symbol.getNameZh(), symbol.getNameEn(), q.price(),
                q.change(), q.changePct(), q.reference(), q.referenceType(), q.tradeDate(),
                ScreenerDtos.timestamp(q.tradeTime()), ScreenerDtos.timestamp(q.fetchedAt()), q.source(),
                q.checkSource(), q.deviationPct(), q.status());
    }
}
