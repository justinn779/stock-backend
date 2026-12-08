package tw.justin.stockwash.ingestion;

import java.util.List;

/**
 * 單一報價來源的抽象介面，之後洗價引擎會比對同一標的在不同來源的結果。
 */
public interface QuoteSource {

    String sourceName();

    List<RawQuoteDto> fetch(List<String> symbols);
}
