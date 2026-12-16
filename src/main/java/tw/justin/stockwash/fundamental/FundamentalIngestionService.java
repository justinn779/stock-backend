package tw.justin.stockwash.fundamental;

import java.util.List;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.MarketDataService;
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
    private final FundamentalMetricRepository fundamentalMetricRepository;

    public FundamentalIngestionService(MarketDataService marketData, TwDailyRefresher refresher,
            FundamentalMetricRepository fundamentalMetricRepository) {
        this.marketData = marketData;
        this.refresher = refresher;
        this.fundamentalMetricRepository = fundamentalMetricRepository;
    }

    public List<FundamentalMetricDto> ingestTwFundamentals() {
        List<String> codes = marketData.trackedCodes();
        if (codes.isEmpty()) {
            return List.of();
        }
        refresher.refreshFundamentals();
        return codes.stream()
                .flatMap(code -> fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code).stream().limit(1))
                .map(FundamentalMetricDto::from).toList();
    }
}
