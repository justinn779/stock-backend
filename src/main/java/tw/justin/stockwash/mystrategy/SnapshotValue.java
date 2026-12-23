package tw.justin.stockwash.mystrategy;

/**
 * 快照裡每檔股票另外存的數值，給「可用的條件」用（BE10 的代號對應見 {@code ConditionKey}）。
 * 一律用當天收盤資料計算；沒有資料是 NaN，條件視為不成立。順序就是存檔順序，改了要提高格式版本。
 * <p>
 * 不必存的：短期技術評分（由子訊號以標準權重算出）、短期籌碼評分（即 {@code chip}）、收盤價（在日線裡）、
 * 漲跌幅（用 {@link #PREV_CLOSE} 和還原係數算出）。
 */
public enum SnapshotValue {
    /** 三大法人合計買賣超（股），當天沒有資料是 NaN */
    INSTITUTIONAL_NET,
    /** 外資買賣超（股） */
    FOREIGN_NET,
    /** 中期技術評分 −1～1 */
    TECHNICAL_MID,
    /** 長期技術評分 −1～1 */
    TECHNICAL_LONG,
    /** 中期籌碼評分 −1～1 */
    CHIP_MID,
    /** 收盤價 − 5 日均線 */
    VS_MA5,
    VS_MA10,
    VS_MA20,
    RSI14,
    MACD_HIST,
    /** 收盤價 − 布林上緣 */
    BOLL_UPPER_DIFF,
    BOLL_LOWER_DIFF,
    /** 當日量 ÷ 近 20 日均量（含當日） */
    VOLUME_RATIO,
    /** 前一個有成交的交易日收盤價，未還原 */
    PREV_CLOSE
}
