package tw.justin.stockwash.api;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.quote.QuoteService;
import tw.justin.stockwash.schedule.MarketHoursService;
import tw.justin.stockwash.smartorder.SmartOrderSchedulerService;

/**
 * 喚醒端點：後端每 10 分鐘從公開網址呼叫自己，GitHub 排程在開盤前備援。
 * 不需要驗證，所以回應只有市場是否開盤；抓報價、檢查條件、補做收盤判斷都在背景進行，立刻返回。
 */
@RestController
@RequestMapping("/api/health")
public class HealthController {

    private final QuoteService quotes;
    private final SmartOrderSchedulerService smartOrders;
    private final MarketHoursService hours;

    public HealthController(QuoteService quotes, SmartOrderSchedulerService smartOrders, MarketHoursService hours) {
        this.quotes = quotes;
        this.smartOrders = smartOrders;
        this.hours = hours;
    }

    @GetMapping("/wake")
    public Map<String, Object> wake() {
        boolean twOpen = hours.isOpen("TW");
        boolean usOpen = hours.isOpen("US");
        // 盤中檢查自己會先抓報價；這裡另外觸發，排程關閉（本機、QA）時網頁也能拿到新報價
        if (twOpen) {
            quotes.refreshIfDue("TW");
        }
        if (usOpen) {
            quotes.refreshIfDue("US");
        }
        smartOrders.wake();
        return Map.of("status", "OK", "twOpen", twOpen, "usOpen", usOpen);
    }
}
