package tw.justin.stockwash.mystrategy;

/** 會讓股價不連續、需要還原的公司事件。 */
public enum EventType {
    /** 除權、除息 */
    DIVIDEND,
    /** 減資 */
    CAPITAL_REDUCTION,
    /** 面額變更 */
    PAR_VALUE_CHANGE,
    /** ETF 分割（目前只有 0050） */
    SPLIT
}
