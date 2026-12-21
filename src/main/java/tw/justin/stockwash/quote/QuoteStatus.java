package tw.justin.stockwash.quote;

/** 報價可不可靠，條件見 {@link QuoteViewer}。 */
public enum QuoteStatus {
    OK, STALE, MISMATCH, CLOSED, NO_DATA
}
