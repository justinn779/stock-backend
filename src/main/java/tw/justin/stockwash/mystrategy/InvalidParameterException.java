package tw.justin.stockwash.mystrategy;

/**
 * 400 {@code INVALID_PARAMETER}，多一個欄位 {@code field}（例如 {@code strategy.exit.maxHoldingDays}，沒有對應欄位時為 null）。
 * 訊息要說明怎麼改，前端會直接顯示。
 */
public class InvalidParameterException extends RuntimeException {

    private final String field;

    public InvalidParameterException(String field, String message) {
        super(message);
        this.field = field;
    }

    public String field() {
        return field;
    }
}
