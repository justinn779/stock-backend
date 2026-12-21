package tw.justin.stockwash.quote;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import tw.justin.stockwash.schedule.MarketHoursService;

/**
 * 採用的報價，以及和檢查來源比較的結果。每檔只留最新一筆在記憶體。
 *
 * @param fetchedAt      抓到這個價格的時間。早於收盤時，這個價格不能當收盤價
 * @param checkTradeTime 檢查來源的成交時間，重新啟動後不知道，是 null
 * @param reference      來源給的比較基準，和 tradeDate 同一天；沒有就是 null，讀取時再用日線補
 */
public record LiveQuote(String market, String code, QuoteOrigin source, BigDecimal price, LocalDate tradeDate,
        Instant tradeTime, Instant fetchedAt, int sourceCount, QuoteOrigin checkSource, BigDecimal deviationPct,
        Instant checkTradeTime, BigDecimal reference, ReferenceType referenceType) {

    /** 除了抓取時間以外都沒變，不必再存一筆。 */
    boolean sameAs(LiveQuote other) {
        return other != null && source == other.source && same(price, other.price)
                && Objects.equals(tradeTime, other.tradeTime) && checkSource == other.checkSource
                && same(deviationPct, other.deviationPct) && same(reference, other.reference)
                && referenceType == other.referenceType;
    }

    /** 收盤後才抓到的，可以當那一天的收盤價。 */
    boolean isClosePrice() {
        return !fetchedAt.isBefore(MarketHoursService.closeReadyAt(market, tradeDate));
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? a == b : a.compareTo(b) == 0;
    }
}
