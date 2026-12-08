package tw.justin.stockwash.signal;

import java.util.List;
import tw.justin.stockwash.persistence.CleanQuote;

/**
 * 訊號策略共用介面：輸入某標的由舊到新排序的清洗後報價歷史，輸出判斷結果。
 */
public interface SignalStrategy {

    String name();

    SignalResult evaluate(String symbol, List<CleanQuote> history);
}
