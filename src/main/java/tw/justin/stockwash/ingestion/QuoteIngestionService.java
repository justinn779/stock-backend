package tw.justin.stockwash.ingestion;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.config.IngestionProperties;
import tw.justin.stockwash.persistence.CleanQuote;
import tw.justin.stockwash.persistence.RawQuote;
import tw.justin.stockwash.persistence.RawQuoteRepository;
import tw.justin.stockwash.washing.QuoteWashingService;

/**
 * 串接各來源 adapter，把抓到的原始報價存進 DB，再交給洗價引擎產出清洗後報價。
 */
@Service
public class QuoteIngestionService {

    private static final Logger log = LoggerFactory.getLogger(QuoteIngestionService.class);

    private final TwMisQuoteSource twMisQuoteSource;
    private final FugleWebSocketQuoteSource fugleWebSocketQuoteSource;
    private final AlpacaQuoteSource alpacaQuoteSource;
    private final YahooFinanceQuoteSource yahooFinanceQuoteSource;
    private final IngestionProperties ingestionProperties;
    private final RawQuoteRepository rawQuoteRepository;
    private final QuoteWashingService quoteWashingService;

    public QuoteIngestionService(TwMisQuoteSource twMisQuoteSource,
            FugleWebSocketQuoteSource fugleWebSocketQuoteSource,
            AlpacaQuoteSource alpacaQuoteSource,
            YahooFinanceQuoteSource yahooFinanceQuoteSource,
            IngestionProperties ingestionProperties,
            RawQuoteRepository rawQuoteRepository,
            QuoteWashingService quoteWashingService) {
        this.twMisQuoteSource = twMisQuoteSource;
        this.fugleWebSocketQuoteSource = fugleWebSocketQuoteSource;
        this.alpacaQuoteSource = alpacaQuoteSource;
        this.yahooFinanceQuoteSource = yahooFinanceQuoteSource;
        this.ingestionProperties = ingestionProperties;
        this.rawQuoteRepository = rawQuoteRepository;
        this.quoteWashingService = quoteWashingService;
    }

    public IngestResult ingestAll() {
        List<RawQuoteDto> dtos = new ArrayList<>();
        dtos.addAll(safeFetch(twMisQuoteSource, ingestionProperties.getTwSymbolCodes()));
        dtos.addAll(safeFetch(fugleWebSocketQuoteSource, ingestionProperties.getTwSymbolCodes()));
        dtos.addAll(safeFetch(alpacaQuoteSource, ingestionProperties.getUsSymbolCodes()));
        dtos.addAll(safeFetch(yahooFinanceQuoteSource, ingestionProperties.getUsSymbolCodes()));

        Instant fetchedAt = Instant.now();
        List<RawQuote> entities = dtos.stream()
                .map(dto -> new RawQuote(dto.symbol(), dto.market(), dto.source(), dto.price(), dto.bid(),
                        dto.ask(), dto.volume(), dto.sourceTimestamp(), fetchedAt))
                .toList();
        List<RawQuote> savedRaw = rawQuoteRepository.saveAll(entities);

        List<CleanQuote> cleanQuotes = quoteWashingService.wash(dtos);

        return new IngestResult(savedRaw, cleanQuotes);
    }

    private List<RawQuoteDto> safeFetch(QuoteSource source, List<String> symbols) {
        try {
            List<RawQuoteDto> fetched = source.fetch(symbols);
            log.info("{} 抓到 {} 筆報價", source.sourceName(), fetched.size());
            return fetched;
        } catch (Exception e) {
            log.error("{} 抓取失敗：{}", source.sourceName(), e.getMessage());
            return List.of();
        }
    }
}
