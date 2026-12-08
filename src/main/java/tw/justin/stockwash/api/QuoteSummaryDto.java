package tw.justin.stockwash.api;

import java.math.BigDecimal;
import java.time.Instant;
import tw.justin.stockwash.config.IngestionProperties;
import tw.justin.stockwash.persistence.CleanQuote;

/**
 * 給前端用的單一標的最新清洗後報價摘要。
 */
public record QuoteSummaryDto(String symbol, String market, String nameZh, String nameEn, BigDecimal price,
        BigDecimal confidence, Integer sourceCount, BigDecimal maxDeviationPct, Instant ts) {

    public static QuoteSummaryDto from(CleanQuote quote) {
        return from(quote, null);
    }

    public static QuoteSummaryDto from(CleanQuote quote, IngestionProperties.SymbolEntry entry) {
        return new QuoteSummaryDto(quote.getSymbol(), quote.getMarket(),
                entry == null ? null : entry.nameZh(), entry == null ? null : entry.nameEn(),
                quote.getPrice(), quote.getConfidence(), quote.getSourceCount(), quote.getMaxDeviationPct(),
                quote.getTs());
    }
}
