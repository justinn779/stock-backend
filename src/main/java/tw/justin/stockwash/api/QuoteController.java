package tw.justin.stockwash.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.config.IngestionProperties;
import tw.justin.stockwash.persistence.CleanQuote;
import tw.justin.stockwash.persistence.CleanQuoteRepository;

/**
 * 給前端儀表板用的清洗後報價查詢端點。
 */
@RestController
public class QuoteController {

    private final CleanQuoteRepository cleanQuoteRepository;
    private final IngestionProperties ingestionProperties;

    public QuoteController(CleanQuoteRepository cleanQuoteRepository, IngestionProperties ingestionProperties) {
        this.cleanQuoteRepository = cleanQuoteRepository;
        this.ingestionProperties = ingestionProperties;
    }

    @GetMapping("/api/quotes")
    public List<QuoteSummaryDto> latest(@RequestParam(required = false) String market) {
        List<String> symbols = symbolsForMarket(market);
        List<QuoteSummaryDto> result = new ArrayList<>();
        for (String symbol : symbols) {
            List<CleanQuote> history = cleanQuoteRepository.findTop50BySymbolOrderByTsDesc(symbol);
            if (!history.isEmpty()) {
                result.add(QuoteSummaryDto.from(history.get(0), ingestionProperties.findEntry(symbol)));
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

    private List<String> symbolsForMarket(String market) {
        if ("TW".equalsIgnoreCase(market)) {
            return ingestionProperties.getTwSymbolCodes();
        }
        if ("US".equalsIgnoreCase(market)) {
            return ingestionProperties.getUsSymbolCodes();
        }
        List<String> all = new ArrayList<>(ingestionProperties.getTwSymbolCodes());
        all.addAll(ingestionProperties.getUsSymbolCodes());
        return all;
    }
}
