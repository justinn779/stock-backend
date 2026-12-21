package tw.justin.stockwash.chip;

import java.util.List;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.MarketDataService;
import tw.justin.stockwash.market.MarketLock;
import tw.justin.stockwash.market.TwDailyRefresher;
import tw.justin.stockwash.persistence.ChipMetricRepository;

/**
 * 更新台股籌碼面（三大法人買賣超、融資融券餘額），上市與上櫃都有。
 * 資料由 {@link MarketDataService} 以全市場為單位寫入，這裡只負責觸發並回傳自選股的最新一筆。
 */
@Service
public class ChipIngestionService {

    private final MarketDataService marketData;
    private final TwDailyRefresher refresher;
    private final MarketLock marketLock;
    private final ChipMetricRepository chipMetricRepository;

    public ChipIngestionService(MarketDataService marketData, TwDailyRefresher refresher, MarketLock marketLock,
            ChipMetricRepository chipMetricRepository) {
        this.marketData = marketData;
        this.refresher = refresher;
        this.marketLock = marketLock;
        this.chipMetricRepository = chipMetricRepository;
    }

    /** 盤後排程用：一定要抓到當天的資料，背景工作正在執行時會等到輪到為止。 */
    public List<ChipMetricDto> ingestTwChipData() {
        refresh();
        return latest();
    }

    /** 網頁的「更新」用：背景工作正在等待來源時略過抓取，直接回傳資料庫已有的資料。 */
    public List<ChipMetricDto> refreshForWeb() {
        marketLock.runBriefly(this::refresh);
        return latest();
    }

    private void refresh() {
        List<String> codes = marketData.trackedCodes();
        if (codes.isEmpty()) {
            return;
        }
        refresher.refreshChips();
    }

    private List<ChipMetricDto> latest() {
        return marketData.trackedCodes().stream()
                .flatMap(code -> chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc(code).stream().limit(1))
                .map(ChipMetricDto::from).toList();
    }
}
