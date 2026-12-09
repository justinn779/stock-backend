package tw.justin.stockwash.schedule;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.chip.ChipIngestionService;
import tw.justin.stockwash.fundamental.FundamentalIngestionService;
import tw.justin.stockwash.macro.MacroIngestionService;
import tw.justin.stockwash.macro.UsMacroIngestionService;
import tw.justin.stockwash.marketindex.IndexPriceIngestionService;
import tw.justin.stockwash.price.PriceIngestionService;
import tw.justin.stockwash.price.UsPriceIngestionService;
import tw.justin.stockwash.uschip.UsChipIngestionService;
import tw.justin.stockwash.usfundamental.UsFundamentalIngestionService;

/**
 * 把原本全部要手動呼叫 /api/xxx/run 的籌碼/總經/基本面/價格資料抓取排程化，
 * 確保智慧單的「隔日條件」每天都吃得到當天最新資料，不用再靠人工按「更新」。
 * 不接假日行事曆（與既有 marketStatus 簡化一致）：遇到休市日照跑，資料來源當天若無資料會自然回傳空結果。
 */
@Service
public class DailyIngestionScheduler {

    private static final Logger log = LoggerFactory.getLogger(DailyIngestionScheduler.class);

    private final ChipIngestionService chipIngestionService;
    private final FundamentalIngestionService fundamentalIngestionService;
    private final MacroIngestionService macroIngestionService;
    private final PriceIngestionService priceIngestionService;
    private final IndexPriceIngestionService indexPriceIngestionService;
    private final UsMacroIngestionService usMacroIngestionService;
    private final UsFundamentalIngestionService usFundamentalIngestionService;
    private final UsPriceIngestionService usPriceIngestionService;
    private final UsChipIngestionService usChipIngestionService;

    @Value("${stockwash.scheduler.enabled:true}")
    private boolean schedulerEnabled;

    public DailyIngestionScheduler(ChipIngestionService chipIngestionService,
            FundamentalIngestionService fundamentalIngestionService,
            MacroIngestionService macroIngestionService,
            PriceIngestionService priceIngestionService,
            IndexPriceIngestionService indexPriceIngestionService,
            UsMacroIngestionService usMacroIngestionService,
            UsFundamentalIngestionService usFundamentalIngestionService,
            UsPriceIngestionService usPriceIngestionService,
            UsChipIngestionService usChipIngestionService) {
        this.chipIngestionService = chipIngestionService;
        this.fundamentalIngestionService = fundamentalIngestionService;
        this.macroIngestionService = macroIngestionService;
        this.priceIngestionService = priceIngestionService;
        this.indexPriceIngestionService = indexPriceIngestionService;
        this.usMacroIngestionService = usMacroIngestionService;
        this.usFundamentalIngestionService = usFundamentalIngestionService;
        this.usPriceIngestionService = usPriceIngestionService;
        this.usChipIngestionService = usChipIngestionService;
    }

    /** 台股收盤後（台北時間週一到週五 15:00）：籌碼、基本面、總經、價格、大盤指數。 */
    @Scheduled(cron = "0 0 15 * * MON-FRI", zone = "Asia/Taipei")
    public void refreshTwData() {
        if (!schedulerEnabled) {
            return;
        }
        log.info("每日排程：開始更新台股籌碼/基本面/總經/價格/大盤指數資料");
        runSafely("台股籌碼", chipIngestionService::ingestTwChipData);
        runSafely("台股基本面", fundamentalIngestionService::ingestTwFundamentals);
        runSafely("台股總經", macroIngestionService::ingestMacroIndicators);
        runSafely("台股價格", priceIngestionService::ingestTwPriceHistory);
        runSafely("大盤指數", indexPriceIngestionService::ingestTaiexHistory);
        log.info("每日排程：台股資料更新完成");
    }

    /** 美股收盤後（台北時間週二到週六 06:30，對應美股前一個交易日收盤）：基本面、總經、價格、內部人申報。 */
    @Scheduled(cron = "0 30 6 * * TUE-SAT", zone = "Asia/Taipei")
    public void refreshUsData() {
        if (!schedulerEnabled) {
            return;
        }
        log.info("每日排程：開始更新美股總經/基本面/價格/籌碼資料");
        runSafely("美股總經", usMacroIngestionService::ingestUsMacroIndicators);
        runSafely("美股基本面", usFundamentalIngestionService::ingestUsFundamentals);
        runSafely("美股價格", usPriceIngestionService::ingestUsPriceHistory);
        runSafely("美股籌碼(內部人申報)", usChipIngestionService::ingestUsChip);
        log.info("每日排程：美股資料更新完成");
    }

    private void runSafely(String label, Runnable task) {
        try {
            task.run();
        } catch (Exception e) {
            log.error("每日排程：{} 更新失敗：{}", label, e.getMessage(), e);
        }
    }
}
