package tw.justin.stockwash.api;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.quote.QuoteService;
import tw.justin.stockwash.quote.QuoteStore;
import tw.justin.stockwash.screener.ScreenerDtos;

/** 即時報價。 */
@RestController
public class QuoteController {

    private final QuoteService quotes;
    private final QuoteStore store;

    public QuoteController(QuoteService quotes, QuoteStore store) {
        this.quotes = quotes;
        this.store = store;
    }

    public record HistoryPoint(String ts, BigDecimal price) {
    }

    /** 立刻回傳現有資料，需要時在背景補抓，下一次讀取才會看到新的。 */
    @GetMapping("/api/quotes")
    public List<QuoteDto> latest(@RequestParam(required = false) String market) {
        QuoteService.MARKETS.stream().filter(m -> market == null || m.equalsIgnoreCase(market))
                .forEach(quotes::refreshIfDue);
        return current(market);
    }

    /** 網頁的「更新」按鈕：等抓取完成才回傳。 */
    @GetMapping("/api/ingestion/run")
    public List<QuoteDto> refresh() {
        quotes.refreshNow();
        return current(null);
    }

    @GetMapping("/api/quotes/{symbol}/history")
    public List<HistoryPoint> history(@PathVariable String symbol) {
        return store.history(symbol).stream()
                .map(p -> new HistoryPoint(ScreenerDtos.timestamp(p.tradeTime()), p.price())).toList();
    }

    private List<QuoteDto> current(String market) {
        return quotes.views(market).entrySet().stream().map(e -> QuoteDto.from(e.getKey(), e.getValue())).toList();
    }
}
