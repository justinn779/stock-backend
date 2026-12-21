package tw.justin.stockwash.quote;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 一個來源對一檔股票的回覆。
 *
 * @param price         最近成交價。沒有成交價就是 null，不能用昨收或買賣價代替
 * @param tradeTime     成交時間，和 price 同時有值或同時是 null
 * @param reference     比較基準，來源沒有提供就是 null
 * @param referenceDate 比較基準屬於哪一個交易日。開盤前來源可能已經給今天的基準，但成交價還是昨天的
 */
public record SourceQuote(String code, QuoteOrigin origin, BigDecimal price, Instant tradeTime, BigDecimal reference,
        LocalDate referenceDate) {

    public SourceQuote {
        price = positive(price);
        reference = positive(reference);
        if (price == null || tradeTime == null) {
            price = null;
            tradeTime = null;
        }
        if (reference == null || referenceDate == null) {
            reference = null;
            referenceDate = null;
        }
    }

    public boolean hasTrade() {
        return price != null;
    }

    private static BigDecimal positive(BigDecimal value) {
        return value == null || value.signum() <= 0 ? null : value;
    }
}
