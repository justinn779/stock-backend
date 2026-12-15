package tw.justin.stockwash.screener;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.DateTimeException;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 每日訊號篩選。參數都先收字串再自行檢查，這樣錯誤格式才能統一，
 * 而且沒有憑證的請求一定先得到 401，不會先看到參數錯誤。
 */
@RestController
@RequestMapping("/api/screener")
public class ScreenerController {

    private static final Logger log = LoggerFactory.getLogger(ScreenerController.class);
    private static final int MAX_PAGE_SIZE = 100;
    private static final String BEARER = "Bearer ";

    private final ScreenerQueryService queryService;
    private final ScreenerRunService runService;
    private final ScreenerProperties properties;

    private static final class ApiException extends RuntimeException {
        private final HttpStatus status;
        private final String code;

        ApiException(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    public ScreenerController(ScreenerQueryService queryService, ScreenerRunService runService,
            ScreenerProperties properties) {
        this.queryService = queryService;
        this.runService = runService;
        this.properties = properties;
    }

    @GetMapping("/signals")
    public ScreenerDtos.SignalList signals(@RequestParam(required = false) String date) {
        return queryService.signals(parseDate(date)).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "SIGNALS_NOT_FOUND", "這一天沒有篩選結果"));
    }

    @GetMapping("/predictions")
    public ScreenerDtos.PredictionPage predictions(@RequestParam(required = false) String direction,
            @RequestParam(required = false) String strategyVersion, @RequestParam(defaultValue = "0") String page,
            @RequestParam(defaultValue = "30") String size) {
        return queryService.predictions(parseDirection(direction), blankToNull(strategyVersion),
                parseInt("page", page, 0, Integer.MAX_VALUE), parseInt("size", size, 1, MAX_PAGE_SIZE));
    }

    @GetMapping("/performance")
    public ScreenerDtos.Performance performance(@RequestParam(required = false) String direction,
            @RequestParam(required = false) String strategyVersion) {
        return queryService.performance(parseDirection(direction), blankToNull(strategyVersion));
    }

    @PostMapping("/runs")
    public ResponseEntity<ScreenerDtos.RunResponse> trigger(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireToken(authorization);
        ScreenerRunService.Trigger trigger = runService.trigger();
        return ResponseEntity.status(trigger.active() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(queryService.toResponse(trigger.run()));
    }

    @GetMapping("/runs/{id}")
    public ScreenerDtos.RunResponse run(@PathVariable String id,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireToken(authorization);
        long runId;
        try {
            runId = Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw invalid("id 必須是數字");
        }
        return queryService.run(runId).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "RUN_NOT_FOUND", "查無這筆執行紀錄"));
    }

    private void requireToken(String authorization) {
        String expected = properties.triggerToken();
        String actual = authorization != null && authorization.startsWith(BEARER)
                ? authorization.substring(BEARER.length()).strip() : "";
        // 沒有設定憑證時一律拒絕。比對雜湊值，花費的時間不會透露內容或長度
        if (expected == null || expected.isBlank() || !MessageDigest.isEqual(sha256(expected.strip()), sha256(actual))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "需要有效的憑證");
        }
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LocalDate parseDate(String text) {
        if (blankToNull(text) == null) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeException e) {
            throw invalid("date 的格式必須是 YYYY-MM-DD");
        }
    }

    private static Direction parseDirection(String text) {
        if (blankToNull(text) == null) {
            return null;
        }
        try {
            return Direction.valueOf(text);
        } catch (IllegalArgumentException e) {
            throw invalid("direction 必須是 LONG 或 SHORT");
        }
    }

    private static int parseInt(String name, String text, int min, int max) {
        try {
            int value = Integer.parseInt(text);
            if (value >= min && value <= max) {
                return value;
            }
        } catch (NumberFormatException e) {
            // 和超出範圍回同一種錯誤
        }
        throw invalid(name + (max == Integer.MAX_VALUE ? " 必須是 0 以上的整數" : " 必須是 " + min + "～" + max + " 的整數"));
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", message);
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ScreenerDtos.ErrorResponse> handle(ApiException e) {
        return ResponseEntity.status(e.status).body(new ScreenerDtos.ErrorResponse(e.code, e.getMessage()));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ScreenerDtos.ErrorResponse> handleUnexpected(RuntimeException e) {
        log.error("篩選 API 發生未預期的錯誤", e);
        return ResponseEntity.internalServerError()
                .body(new ScreenerDtos.ErrorResponse("INTERNAL_ERROR", "系統暫時無法處理，請稍後再試"));
    }
}
