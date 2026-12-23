package tw.justin.stockwash.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tw.justin.stockwash.mystrategy.MyStrategyController;
import tw.justin.stockwash.screener.ScreenerController;
import tw.justin.stockwash.strategy.StrategyController;

/** 篩選與策略 API 統一的錯誤格式。其他端點維持原本的行為。 */
@RestControllerAdvice(assignableTypes = { ScreenerController.class, StrategyController.class,
        MyStrategyController.class })
public class ApiErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);

    public record ErrorResponse(String code, String message) {
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handle(ApiException e) {
        return ResponseEntity.status(e.status()).body(new ErrorResponse(e.code(), e.getMessage()));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ErrorResponse> handleUnexpected(RuntimeException e) {
        log.error("API 發生未預期的錯誤", e);
        return ResponseEntity.internalServerError().body(new ErrorResponse("INTERNAL_ERROR", "系統暫時無法處理，請稍後再試"));
    }
}
