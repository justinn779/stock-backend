package tw.justin.stockwash.market;

import java.time.LocalDate;
import java.util.Set;
import java.util.function.IntConsumer;
import org.springframework.stereotype.Service;

/** 由新到舊補齊全市場的股價、法人和融資融券。已完成的日子會跳過，所以中斷後可以接續。 */
@Service
public class HistoryBackfill {

    private final MarketDataService marketData;
    private final MarketDataStore store;

    public HistoryBackfill(MarketDataService marketData, MarketDataStore store) {
        this.marketData = marketData;
        this.store = store;
    }

    /**
     * @param days       需要幾個交易日，包含 dataDate
     * @param marginDays 最近幾個交易日要有融資融券。資料日當天最晚公布，這裡不處理
     * @param beforeDay  處理每個日子之前呼叫，丟出例外就會停止
     * @param onDay      完成一個交易日後呼叫，參數是累計天數
     * @return 補到的交易日數。來源沒有更早的資料時會少於 days
     */
    public int collect(LocalDate dataDate, int days, int marginDays, Runnable beforeDay, IntConsumer onDay) {
        LocalDate oldest = dataDate.minusDays(days * 2L + 60);
        Set<LocalDate> finished = store.fullyCollectedDays(oldest, dataDate, marginDays);
        int done = 0;
        for (LocalDate date = dataDate; done < days && !date.isBefore(oldest); date = TwDates.previousWeekday(date)) {
            if (finished.contains(date)) {
                done++;
                continue;
            }
            beforeDay.run();
            if (!marketData.ensurePrices(date)) {
                continue;
            }
            for (Exchange exchange : Exchange.values()) {
                marketData.ensureInstitutional(exchange, date);
            }
            if (done > 0 && done < marginDays) {
                for (Exchange exchange : Exchange.values()) {
                    marketData.ensureMargin(exchange, date);
                }
            }
            done++;
            onDay.accept(done);
        }
        if (done > 0) {
            store.deleteChipOutsideTradingDays(store.tradingDays(dataDate, done).get(done - 1));
        }
        return done;
    }
}
