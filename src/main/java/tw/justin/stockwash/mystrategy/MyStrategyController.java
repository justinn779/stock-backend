package tw.justin.stockwash.mystrategy;

import java.time.LocalDate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.api.ApiException;
import tw.justin.stockwash.api.ApiParams;
import tw.justin.stockwash.screener.ScreenerDtos;
import tw.justin.stockwash.screener.ScreenerProperties;

/** 我的策略（api.md v3）：試算、快照觸發（007-1）與條件清單（007-2）。 */
@RestController
@RequestMapping("/api/my-strategy")
public class MyStrategyController {

    /** api.md 的 {@code SnapshotRun}。 */
    public record SnapshotRunResponse(long id, LocalDate dataDate, String status, String step, String message,
            String startedAt, String finishedAt) {

        static SnapshotRunResponse of(SnapshotRunStore.Run run) {
            return new SnapshotRunResponse(run.id(), run.dataDate(), run.status().name(), run.step(), run.message(),
                    ScreenerDtos.timestamp(run.startedAt()), ScreenerDtos.timestamp(run.finishedAt()));
        }
    }

    private final StrategyDataService data;
    private final ScreenerProperties screener;
    private final TrialService trials;

    public MyStrategyController(StrategyDataService data, ScreenerProperties screener, TrialService trials) {
        this.data = data;
        this.screener = screener;
        this.trials = trials;
    }

    @GetMapping("/options")
    public TrialOptions.Options options() {
        return TrialOptions.options();
    }

    @PostMapping("/trials")
    public ResponseEntity<TrialService.Trial> submitTrial(@RequestBody(required = false) String body,
            HttpServletRequest request) {
        TrialService.Submission submission = trials.submit(body, clientIp(request));
        return ResponseEntity.status(submission.finished() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .body(submission.trial());
    }

    @GetMapping("/trials/{id}")
    public TrialService.Trial trial(@PathVariable String id) {
        return trials.find(id);
    }

    @GetMapping("/trials/{id}/trades")
    public TrialService.TradePage trialTrades(@PathVariable String id,
            @RequestParam(required = false) String page, @RequestParam(required = false) String size) {
        return trials.trades(id, number("page", page, 0), number("size", size, 50));
    }

    @PostMapping("/snapshot-runs")
    public ResponseEntity<SnapshotRunResponse> triggerSnapshot(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireToken(authorization);
        StrategyDataService.Trigger trigger = data.trigger();
        return ResponseEntity.status(trigger.active() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(SnapshotRunResponse.of(trigger.run()));
    }

    @GetMapping("/snapshot-runs/{id}")
    public SnapshotRunResponse snapshotRun(@PathVariable String id,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireToken(authorization);
        return data.run(ApiParams.id(id)).map(SnapshotRunResponse::of).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "RUN_NOT_FOUND", "查無這筆執行紀錄"));
    }

    /**
     * Render 前面的代理會把真正的來源附加在 X-Forwarded-For 的最後；前面的值可以由使用者偽造，所以只取最右邊的。
     */
    static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] parts = forwarded.split(",");
            String last = parts[parts.length - 1].trim();
            if (!last.isEmpty()) {
                return last;
            }
        }
        return request.getRemoteAddr();
    }

    private static int number(String field, String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            throw new InvalidParameterException(field, "「" + FieldLabels.name(field) + "」必須是整數");
        }
    }

    private void requireToken(String authorization) {
        ApiParams.requireToken(authorization, screener.triggerToken(), 0);
    }
}
