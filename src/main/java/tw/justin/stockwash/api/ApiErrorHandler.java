package tw.justin.stockwash.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tw.justin.stockwash.mystrategy.InvalidParameterException;
import tw.justin.stockwash.mystrategy.MyStrategyController;
import tw.justin.stockwash.mystrategy.MyStrategyOverviewController;
import tw.justin.stockwash.mystrategy.RetryLaterException;
import tw.justin.stockwash.screener.ScreenerController;
import tw.justin.stockwash.strategy.StrategyController;

/** 篩選與策略 API 統一的錯誤格式。其他端點維持原本的行為。 */
@RestControllerAdvice(assignableTypes = { ScreenerController.class, StrategyController.class,
        MyStrategyController.class, MyStrategyOverviewController.class })
public class ApiErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);

    public record ErrorResponse(String code, String message) {
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handle(ApiException e) {
        return ResponseEntity.status(e.status()).body(new ErrorResponse(e.code(), e.getMessage()));
    }

    /** 我的策略的 400 多一個 {@code field}。 */
    public record FieldErrorResponse(String code, String message, String field) {
    }

    @ExceptionHandler(InvalidParameterException.class)
    ResponseEntity<FieldErrorResponse> handle(InvalidParameterException e) {
        return ResponseEntity.badRequest().body(new FieldErrorResponse("INVALID_PARAMETER", e.getMessage(), e.field()));
    }

    @ExceptionHandler(RetryLaterException.class)
    ResponseEntity<ErrorResponse> handle(RetryLaterException e) {
        return ResponseEntity.status(e.status()).header(HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfterSeconds()))
                .body(new ErrorResponse(e.code(), e.getMessage()));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ErrorResponse> handleUnexpected(RuntimeException e) {
        log.error("API 發生未預期的錯誤", e);
        return ResponseEntity.internalServerError().body(new ErrorResponse("INTERNAL_ERROR", "系統暫時無法處理，請稍後再試"));
    }
}
