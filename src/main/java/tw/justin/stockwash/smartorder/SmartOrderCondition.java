package tw.justin.stockwash.smartorder;

/**
 * 一條條件：indicatorKey 對應 {@link IndicatorKey}，operator 對應 {@link Operator}，
 * value 統一存字串（數字型指標存數字字串，字串型指標如燈號存中文字樣，例如「紅」「黃紅」）。
 */
public record SmartOrderCondition(String indicatorKey, String operator, String value) {
}
