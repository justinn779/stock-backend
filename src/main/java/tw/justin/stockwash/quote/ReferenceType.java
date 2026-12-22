package tw.justin.stockwash.quote;

/** 漲跌的比較基準。 */
public enum ReferenceType {
    /** 交易所當天的基準價，除權息日已調整。 */
    EXCHANGE,
    /** 前一交易日的收盤價。 */
    PREVIOUS_CLOSE
}
