package tw.justin.stockwash.market;

/** 某個來源拿不到可用的資料。要分清楚「還沒公布」（稍後再試）和「失敗」（連不到、格式改變）。 */
public class SourceException extends RuntimeException {

    public enum Kind {
        /** 來源正常回應，但那一天沒有資料：非交易日或尚未公布。 */
        NO_DATA,
        /** 有資料但明顯不完整，視為還沒公布完。 */
        INCOMPLETE,
        /** 連不到、回應錯誤或格式不符。 */
        FAILED
    }

    private final MarketSource source;
    private final Kind kind;

    public SourceException(MarketSource source, Kind kind, String message) {
        super(message);
        this.source = source;
        this.kind = kind;
    }

    public MarketSource source() {
        return source;
    }

    public Kind kind() {
        return kind;
    }
}
