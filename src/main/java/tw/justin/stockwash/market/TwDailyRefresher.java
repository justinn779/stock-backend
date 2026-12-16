package tw.justin.stockwash.market;

import java.time.Clock;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 給 /run 端點和 15:00 排程用：把「來源已經公布的最近一天」存好。
 * 當天還沒公布就往前一個平日找，資料的日期一律以來源為準。
 */
@Service
public class TwDailyRefresher {

    private static final Logger log = LoggerFactory.getLogger(TwDailyRefresher.class);
    /** 農曆年連假最長約 8 個平日。 */
    private static final int MAX_WEEKDAYS_BACK = 10;

    private final MarketDataService marketData;
    private final Clock clock;

    public TwDailyRefresher(MarketDataService marketData, Clock clock) {
        this.marketData = marketData;
        this.clock = clock;
    }

    public void refreshPrices() {
        refreshLatest(date -> {
        });
    }

    public void refreshChips() {
        refreshLatest(date -> {
            for (Exchange exchange : Exchange.values()) {
                marketData.ensureInstitutional(exchange, date);
            }
            try {
                for (Exchange exchange : Exchange.values()) {
                    marketData.ensureMargin(exchange, date);
                }
            } catch (SourceException e) {
                // 融資融券比法人晚公布，沒有就先留空值，晚上的每日篩選會補上
                log.info("{} 融資融券尚未取得：{} {}", date, e.source(), e.getMessage());
            }
        });
    }

    public void refreshFundamentals() {
        refreshLatest(date -> {
            for (Exchange exchange : Exchange.values()) {
                marketData.ensureFundamentals(exchange, date);
            }
        });
    }

    private interface DayTask {
        void run(LocalDate date);
    }

    private void refreshLatest(DayTask task) {
        LocalDate date = TwDates.dataDate(clock);
        for (int i = 0; i < MAX_WEEKDAYS_BACK; i++) {
            try {
                if (marketData.ensurePrices(date)) {
                    task.run(date);
                    marketData.fillTrackedExtras(date);
                    return;
                }
            } catch (SourceException e) {
                log.warn("{} 的 {} 無法取得：{}", date, e.source(), e.getMessage());
                if (e.kind() == SourceException.Kind.FAILED) {
                    return; // 連不到來源時，往前找也一樣會失敗
                }
            }
            date = TwDates.previousWeekday(date);
        }
    }
}
