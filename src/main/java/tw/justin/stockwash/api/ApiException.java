package tw.justin.stockwash.api;

import org.springframework.http.HttpStatus;

/** 會轉成 {@code {code, message}} 的錯誤。message 會顯示給使用者，不可含內部細節。 */
public final class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", message);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
