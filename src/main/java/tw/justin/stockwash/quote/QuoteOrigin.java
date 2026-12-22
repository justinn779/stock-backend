package tw.justin.stockwash.quote;

/** 報價來源，名稱就是 API 的 {@code source}。 */
public enum QuoteOrigin {
    FUGLE, TWSE_MIS, YAHOO, ALPACA,
    /** 不是即時報價，是日線的收盤價。 */
    DAILY_CLOSE
}
