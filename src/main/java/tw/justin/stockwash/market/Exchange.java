package tw.justin.stockwash.market;

/** 上市（TWSE）或上櫃（TPEX）。 */
public enum Exchange {

    TWSE(".TW"), TPEX(".TWO");

    private final String yahooSuffix;

    Exchange(String yahooSuffix) {
        this.yahooSuffix = yahooSuffix;
    }

    public String yahooSuffix() {
        return yahooSuffix;
    }
}
