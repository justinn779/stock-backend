package tw.justin.stockwash.quote;

import java.util.List;
import java.util.Map;

/** 一個報價來源。失敗的股票不放進結果；整個來源失敗時丟出例外或回傳已取得的部分。 */
public interface QuoteFeed {

    QuoteOrigin origin();

    Map<String, SourceQuote> fetch(List<String> codes, Deadline deadline);
}
