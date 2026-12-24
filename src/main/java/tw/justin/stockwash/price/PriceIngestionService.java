package tw.justin.stockwash.price;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.MarketDataService;
import tw.justin.stockwash.market.MarketLock;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.market.MarketRows;
import tw.justin.stockwash.market.MarketSource;
import tw.justin.stockwash.market.SourceException;
import tw.justin.stockwash.market.StockMonthClient;
import tw.justin.stockwash.market.TwCodes;
import tw.justin.stockwash.market.TwDailyRefresher;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.persistence.PriceHistoryRepository;

/**
 * 更新台股每日 OHLC。當天的資料由 {@link MarketDataService} 以全市場為單位寫入；
 * 歷史不足 180 天的上市自選股，另外用 STOCK_DAY 逐月往前補，每次最多補 4 個月。
 */
@Service
public class PriceIngestionService {

    private static final Logger log = LoggerFactory.getLogger(PriceIngestionService.class);
    private static final int MONTHS_PER_RUN = 4;
    private static final int TARGET_DAYS = 180;

    private final MarketDataService marketData;
    private final MarketDataStore marketDataStore;
    private final TwDailyRefresher refresher;
    private final MarketLock marketLock;
    private final StockMonthClient stockMonthClient;
    private final PriceHistoryRepository priceHistoryRepository;
    private final Clock clock;
    private final int backfillDays;

    public PriceIngestionService(MarketDataService marketData, MarketDataStore marketDataStore,
            TwDailyRefresher refresher, MarketLock marketLock, StockMonthClient stockMonthClient,
            PriceHistoryRepository priceHistoryRepository, Clock clock,
            @Value("${stockwash.screener.backfill-days}") int backfillDays) {
        this.marketData = marketData;
        this.marketDataStore = marketDataStore;
        this.refresher = refresher;
        this.marketLock = marketLock;
        this.stockMonthClient = stockMonthClient;
        this.priceHistoryRepository = priceHistoryRepository;
        this.clock = clock;
        this.backfillDays = backfillDays;
    }

    /** 盤後排程用：一定要抓到當天的資料，背景工作正在執行時會等到輪到為止。 */
    public List<PriceHistoryDto> ingestTwPriceHistory() {
        refresh();
        return latest();
    }

    /** 網頁的「更新」用：背景工作正在等待來源時略過抓取，直接回傳資料庫已有的資料。 */
    public List<PriceHistoryDto> refreshForWeb() {
        marketLock.runBriefly(this::refresh);
        return latest();
    }

    private void refresh() {
        List<String> codes = marketData.fetchCodes();
        if (codes.isEmpty()) {
            return;
        }
        refresher.refreshPrices();

        boolean marketBackfilled = marketDataStore.completedDays(MarketSource.TWSE_PRICE) >= backfillDays;
        for (String code : codes) {
            // 全市場歷史補完後，普通股天數不足就是真的剛上市，不必再逐檔查
            if (marketBackfilled && TwCodes.isCommonStock(code)) {
                continue;
            }
            try {
                backfillMonths(code);
            } catch (SourceException e) {
                log.error("補抓 {} 的歷史日成交失敗：{}", code, e.getMessage());
            }
        }
        log.info("個股日成交(OHLC)資料更新完成，共 {} 檔標的", codes.size());
    }

    private List<PriceHistoryDto> latest() {
        return marketData.trackedCodes().stream().flatMap(code -> history(code).stream()).toList();
    }

    /** 008：新增規則的台股還沒有歷史時補一次（最多 4 個月）。補不到只寫紀錄。 */
    public void backfillHistory(String code) {
        try {
            backfillMonths(code);
        } catch (SourceException e) {
            log.warn("補抓 {} 的歷史日成交失敗：{}", code, e.getMessage());
        }
    }

    private void backfillMonths(String code) {
        List<PriceHistory> existing = priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc(code);
        int days = existing.size();
        LocalDate oldest = days == 0 ? LocalDate.now(clock) : existing.get(days - 1).getTradeDate();
        YearMonth month = YearMonth.from(oldest);
        for (int i = 0; i < MONTHS_PER_RUN && days < TARGET_DAYS; i++) {
            Map<LocalDate, MarketRows.Price> rows = stockMonthClient.month(code, month);
            if (rows.isEmpty()) {
                return;
            }
            for (Map.Entry<LocalDate, MarketRows.Price> row : rows.entrySet()) {
                Set<String> found = marketDataStore.existingCodes("price_history", "trade_date", row.getKey(),
                        List.of(code));
                if (found.isEmpty()) {
                    marketDataStore.writePrices(row.getKey(), List.of(row.getValue()));
                    days++;
                }
            }
            month = month.minusMonths(1);
        }
    }

    public List<PriceHistoryDto> history(String code) {
        List<PriceHistory> history = new ArrayList<>(priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc(code));
        Collections.reverse(history);
        return PriceHistoryDto.fromSeries(history);
    }
}
