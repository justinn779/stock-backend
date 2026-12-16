package tw.justin.stockwash.scoring;

import java.util.List;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.PriceHistory;

/**
 * 台股評分需要的資料，全部由新到舊。筆數要固定（日線 180、籌碼 30），
 * 因為 EMA 的起點會影響 MACD，筆數不同分數就可能不同。
 */
public record TwScoringInput(String code, List<PriceHistory> prices, List<ChipMetric> chips,
        List<FundamentalMetric> fundamentals, List<MacroIndicator> macros) {

    public static final int PRICE_ROWS = 180;
    public static final int CHIP_ROWS = 30;
}
