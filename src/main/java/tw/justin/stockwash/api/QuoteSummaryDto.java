package tw.justin.stockwash.api;

import java.math.BigDecimal;
import java.time.Instant;
import tw.justin.stockwash.persistence.CleanQuote;

/**
 * 給前端用的單一標的最新清洗後報價摘要。
 */
public record QuoteSummaryDto(String symbol, String market, BigDecimal price, BigDecimal confidence,
        Integer sourceCount, BigDecimal maxDeviationPct, Instant ts) {

    public static QuoteSummaryDto from(CleanQuote quote) {
        return new QuoteSummaryDto(quote.getSymbol(), quote.getMarket(), quote.getPrice(), quote.getConfidence(),
                quote.getSourceCount(), quote.getMaxDeviationPct(), quote.getTs());
    }
}
