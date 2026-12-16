package tw.justin.stockwash.chip;

import java.util.List;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.MarketDataService;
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
    private final ChipMetricRepository chipMetricRepository;

    public ChipIngestionService(MarketDataService marketData, TwDailyRefresher refresher,
            ChipMetricRepository chipMetricRepository) {
        this.marketData = marketData;
        this.refresher = refresher;
        this.chipMetricRepository = chipMetricRepository;
    }

    public List<ChipMetricDto> ingestTwChipData() {
        List<String> codes = marketData.trackedCodes();
        if (codes.isEmpty()) {
            return List.of();
        }
        refresher.refreshChips();
        return codes.stream()
                .flatMap(code -> chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc(code).stream().limit(1))
                .map(ChipMetricDto::from).toList();
    }
}
