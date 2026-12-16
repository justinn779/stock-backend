package tw.justin.stockwash.screener;

/** 預測方向：偏多或偏空。 */
public enum Direction {

    LONG, SHORT;

    public boolean isLong() {
        return this == LONG;
    }
}
