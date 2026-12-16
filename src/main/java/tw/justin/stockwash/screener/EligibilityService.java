package tw.justin.stockwash.screener;

import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.market.MarketDataStore;

/** 排除成交金額太小、歷史太短的股票。選股和對照組用同一套條件。 */
@Service
public class EligibilityService {

    static final int MIN_HISTORY_DAYS = 60;
    public static final int TURNOVER_DAYS = 20;
    static final long MIN_AVERAGE_TURNOVER = 50_000_000L;

    private final ScreenerStore store;
    private final MarketDataStore marketData;

    public record Scan(int scannedTwse, int scannedTpex, List<ScreenerStore.Liquidity> eligible) {
    }

    public EligibilityService(ScreenerStore store, MarketDataStore marketData) {
        this.store = store;
        this.marketData = marketData;
    }

    public Scan scan(LocalDate dataDate) {
        List<LocalDate> days = marketData.tradingDays(dataDate, TURNOVER_DAYS);
        if (days.size() < TURNOVER_DAYS) {
            throw new IllegalStateException(dataDate + " 以前的交易日不足 " + TURNOVER_DAYS + " 天");
        }
        List<ScreenerStore.Liquidity> all = store.liquidity(dataDate, days.get(TURNOVER_DAYS - 1));
        int twse = (int) all.stream().filter(row -> row.exchange() == Exchange.TWSE).count();
        return new Scan(twse, all.size() - twse, all.stream().filter(EligibilityService::isEligible).toList());
    }

    /** 平均成交金額是最近 20 個市場交易日的合計 ÷ 20，停牌日以 0 計。 */
    static boolean isEligible(ScreenerStore.Liquidity row) {
        return isEligible(row.historyDays(), row.turnover());
    }

    /** @param turnover 最近 20 個市場交易日的成交金額合計 */
    public static boolean isEligible(int historyDays, long turnover) {
        return historyDays >= MIN_HISTORY_DAYS && turnover >= MIN_AVERAGE_TURNOVER * TURNOVER_DAYS;
    }
}
