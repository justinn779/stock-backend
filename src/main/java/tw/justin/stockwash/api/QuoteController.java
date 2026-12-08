package tw.justin.stockwash.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.CleanQuote;
import tw.justin.stockwash.persistence.CleanQuoteRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 給前端儀表板用的清洗後報價查詢端點。
 */
@RestController
public class QuoteController {

    private final CleanQuoteRepository cleanQuoteRepository;
    private final TrackedSymbolRepository trackedSymbolRepository;

    public QuoteController(CleanQuoteRepository cleanQuoteRepository,
            TrackedSymbolRepository trackedSymbolRepository) {
        this.cleanQuoteRepository = cleanQuoteRepository;
        this.trackedSymbolRepository = trackedSymbolRepository;
    }

    @GetMapping("/api/quotes")
    public List<QuoteSummaryDto> latest(@RequestParam(required = false) String market) {
        List<TrackedSymbol> symbols = symbolsForMarket(market);
        List<QuoteSummaryDto> result = new ArrayList<>();
        for (TrackedSymbol symbol : symbols) {
            List<CleanQuote> history = cleanQuoteRepository.findTop50BySymbolOrderByTsDesc(symbol.getCode());
            if (!history.isEmpty()) {
                result.add(QuoteSummaryDto.from(history.get(0), symbol));
            }
        }
        return result;
    }

    @GetMapping("/api/quotes/{symbol}/history")
    public List<QuoteSummaryDto> history(@PathVariable String symbol) {
        List<CleanQuote> history = new ArrayList<>(cleanQuoteRepository.findTop50BySymbolOrderByTsDesc(symbol));
        Collections.reverse(history);
        return history.stream().map(QuoteSummaryDto::from).toList();
    }

    private List<TrackedSymbol> symbolsForMarket(String market) {
        if ("TW".equalsIgnoreCase(market)) {
            return trackedSymbolRepository.findByMarketOrderByCodeAsc("TW");
        }
        if ("US".equalsIgnoreCase(market)) {
            return trackedSymbolRepository.findByMarketOrderByCodeAsc("US");
        }
        List<TrackedSymbol> all = new ArrayList<>(trackedSymbolRepository.findByMarketOrderByCodeAsc("TW"));
        all.addAll(trackedSymbolRepository.findByMarketOrderByCodeAsc("US"));
        return all;
    }
}
