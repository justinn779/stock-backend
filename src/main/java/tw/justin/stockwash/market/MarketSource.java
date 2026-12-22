package tw.justin.stockwash.market;

/** 來源代號，同時是 API 的 failedSource。 */
public enum MarketSource {

    TWSE_PRICE, TPEX_PRICE,
    TWSE_INSTITUTIONAL, TPEX_INSTITUTIONAL,
    TWSE_MARGIN, TPEX_MARGIN,
    TWSE_VALUATION, TPEX_VALUATION,
    TWSE_REVENUE, TPEX_REVENUE,
    MACRO,
    /** 007：除權息、減資、面額變更、ETF 分割 */
    TWSE_EVENT, TPEX_EVENT,
    /** 007：加權股價報酬指數（含股利） */
    TWSE_INDEX_TR;

    public static MarketSource price(Exchange exchange) {
        return valueOf(exchange + "_PRICE");
    }

    public static MarketSource institutional(Exchange exchange) {
        return valueOf(exchange + "_INSTITUTIONAL");
    }

    public static MarketSource margin(Exchange exchange) {
        return valueOf(exchange + "_MARGIN");
    }

    public static MarketSource valuation(Exchange exchange) {
        return valueOf(exchange + "_VALUATION");
    }

    public static MarketSource revenue(Exchange exchange) {
        return valueOf(exchange + "_REVENUE");
    }
}
