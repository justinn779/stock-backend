package tw.justin.stockwash.ingestion;

import java.util.List;
import tw.justin.stockwash.persistence.CleanQuote;
import tw.justin.stockwash.persistence.RawQuote;

public record IngestResult(List<RawQuote> rawQuotes, List<CleanQuote> cleanQuotes) {
}
