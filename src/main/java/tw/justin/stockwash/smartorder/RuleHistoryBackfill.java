package tw.justin.stockwash.smartorder;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.FetchTargets;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.price.PriceIngestionService;
import tw.justin.stockwash.price.UsPriceIngestionService;

/**
 * 008 BE1：新增或修改啟用中的個股規則，而那一檔還沒有足夠的日線時，在背景補一次歷史，
 * 讓均線、RSI 當天就算得出來。一次只補一檔，照各來源原本的間隔；補不到只寫紀錄。
 */
@Service
public class RuleHistoryBackfill {

    /** 20 日均線要 20 筆、RSI(14) 要 15 筆；已經有 20 筆以上就不補。 */
    static final int ENOUGH_DAYS = 20;

    private static final Logger log = LoggerFactory.getLogger(RuleHistoryBackfill.class);

    private final PriceHistoryRepository prices;
    private final PriceIngestionService tw;
    private final UsPriceIngestionService us;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "rule-history-backfill");
        thread.setDaemon(true);
        return thread;
    });

    public RuleHistoryBackfill(PriceHistoryRepository prices, PriceIngestionService tw, UsPriceIngestionService us) {
        this.prices = prices;
        this.tw = tw;
        this.us = us;
    }

    /** 立刻返回。 */
    public void onSaved(SmartOrderRule rule) {
        if (!FetchTargets.isStockRule(rule)) {
            return;
        }
        String market = rule.getMarket().toUpperCase(Locale.ROOT);
        String code = rule.getCode().trim().toUpperCase(Locale.ROOT);
        worker.execute(() -> backfill(market, code));
    }

    void backfill(String market, String code) {
        try {
            if (prices.findTop180ByCodeOrderByTradeDateDesc(code).size() >= ENOUGH_DAYS) {
                return;
            }
            if ("US".equals(market)) {
                us.backfillHistory(code);
            } else {
                tw.backfillHistory(code);
            }
            log.info("規則股票 {} {} 補歷史日線完成，現有 {} 筆", market, code,
                    prices.findTop180ByCodeOrderByTradeDateDesc(code).size());
        } catch (RuntimeException e) {
            log.warn("規則股票 {} {} 補歷史日線失敗：{}", market, code, e.toString());
        }
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
