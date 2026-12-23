package tw.justin.stockwash.mystrategy;

import org.springframework.http.HttpStatus;

/** 429 或 409 這類「稍後再試」的錯誤，帶 {@code Retry-After} 標頭（秒）。 */
public class RetryLaterException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final long retryAfterSeconds;

    public RetryLaterException(HttpStatus status, String code, String message, long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
