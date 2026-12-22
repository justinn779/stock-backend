package tw.justin.stockwash.quote;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import tw.justin.stockwash.schedule.MarketHoursService;

/** 從主要來源和檢查來源決定採用哪一個價格。不取平均。 */
final class QuotePicker {

    /** 兩個來源的成交時間差超過這個長度，價格本來就可能不同，不比較。 */
    static final Duration COMPARABLE = Duration.ofMinutes(5);

    private QuotePicker() {
    }

    /**
     * 有較新交易日成交的來源優先，同一天就用主要來源。
     *
     * @param open 現在是不是盤中。盤中才要求成交時間接近，收盤後兩邊都是當天最後一筆
     * @return 兩個來源都沒有成交價時是 null
     */
    static LiveQuote pick(String market, String code, SourceQuote primary, SourceQuote check, Instant fetchedAt,
            boolean open) {
        LocalDate primaryDate = tradeDate(market, primary);
        LocalDate checkDate = tradeDate(market, check);
        if (primaryDate == null && checkDate == null) {
            return null;
        }
        boolean usePrimary = primaryDate != null && (checkDate == null || !checkDate.isAfter(primaryDate));
        SourceQuote chosen = usePrimary ? primary : check;
        LocalDate date = usePrimary ? primaryDate : checkDate;
        SourceQuote other = usePrimary && checkDate != null ? check : null;

        BigDecimal deviation = null;
        if (other != null && checkDate.equals(date) && (!open || Duration
                .between(chosen.tradeTime(), other.tradeTime()).abs().compareTo(COMPARABLE) <= 0)) {
            deviation = other.price().subtract(chosen.price()).abs().multiply(BigDecimal.valueOf(100))
                    .divide(chosen.price(), 4, RoundingMode.HALF_UP);
        }
        BigDecimal reference = reference(market, date, primary, check);
        return new LiveQuote(market, code, chosen.origin(), chosen.price(), date, chosen.tradeTime(), fetchedAt,
                (primaryDate == null ? 0 : 1) + (checkDate == null ? 0 : 1),
                deviation == null ? null : other.origin(), deviation, other == null ? null : other.tradeTime(),
                reference, reference == null ? null : typeOf(market));
    }

    /** 台股的基準以 MIS 為準，它確定是交易所的開盤競價基準；其他情況用主要來源。 */
    private static BigDecimal reference(String market, LocalDate date, SourceQuote primary, SourceQuote check) {
        boolean checkFirst = "TW".equals(market);
        BigDecimal first = referenceOf(checkFirst ? check : primary, date);
        return first != null ? first : referenceOf(checkFirst ? primary : check, date);
    }

    private static BigDecimal referenceOf(SourceQuote quote, LocalDate date) {
        return quote != null && date.equals(quote.referenceDate()) ? quote.reference() : null;
    }

    static ReferenceType typeOf(String market) {
        return "TW".equals(market) ? ReferenceType.EXCHANGE : ReferenceType.PREVIOUS_CLOSE;
    }

    private static LocalDate tradeDate(String market, SourceQuote quote) {
        ZoneId zone = MarketHoursService.zone(market);
        return quote == null || !quote.hasTrade() ? null : quote.tradeTime().atZone(zone).toLocalDate();
    }
}
