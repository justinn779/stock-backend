package tw.justin.stockwash.market;

/** 來源代號，同時是 API 的 failedSource。 */
public enum MarketSource {

    TWSE_PRICE, TPEX_PRICE,
    TWSE_INSTITUTIONAL, TPEX_INSTITUTIONAL,
    TWSE_MARGIN, TPEX_MARGIN,
    TWSE_VALUATION, TPEX_VALUATION,
    TWSE_REVENUE, TPEX_REVENUE,
    MACRO;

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
