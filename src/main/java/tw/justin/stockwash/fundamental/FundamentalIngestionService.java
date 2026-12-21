package tw.justin.stockwash.fundamental;

import java.util.List;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.MarketDataService;
import tw.justin.stockwash.market.MarketLock;
import tw.justin.stockwash.market.TwDailyRefresher;
import tw.justin.stockwash.persistence.FundamentalMetricRepository;

/**
 * 更新台股基本面（本益比、殖利率、股價淨值比、最新月營收），上市與上櫃都有。
 * 資料由 {@link MarketDataService} 以全市場為單位寫入，這裡只負責觸發並回傳自選股的最新一筆。
 */
@Service
public class FundamentalIngestionService {

    private final MarketDataService marketData;
    private final TwDailyRefresher refresher;
    private final MarketLock marketLock;
    private final FundamentalMetricRepository fundamentalMetricRepository;

    public FundamentalIngestionService(MarketDataService marketData, TwDailyRefresher refresher, MarketLock marketLock,
            FundamentalMetricRepository fundamentalMetricRepository) {
        this.marketData = marketData;
        this.refresher = refresher;
        this.marketLock = marketLock;
        this.fundamentalMetricRepository = fundamentalMetricRepository;
    }

    /** 盤後排程用：一定要抓到當天的資料，背景工作正在執行時會等到輪到為止。 */
    public List<FundamentalMetricDto> ingestTwFundamentals() {
        refresh();
        return latest();
    }

    /** 網頁的「更新」用：背景工作正在等待來源時略過抓取，直接回傳資料庫已有的資料。 */
    public List<FundamentalMetricDto> refreshForWeb() {
        marketLock.runBriefly(this::refresh);
        return latest();
    }

    private void refresh() {
        List<String> codes = marketData.trackedCodes();
        if (codes.isEmpty()) {
            return;
        }
        refresher.refreshFundamentals();
    }

    private List<FundamentalMetricDto> latest() {
        return marketData.trackedCodes().stream()
                .flatMap(code -> fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code).stream().limit(1))
                .map(FundamentalMetricDto::from).toList();
    }
}
