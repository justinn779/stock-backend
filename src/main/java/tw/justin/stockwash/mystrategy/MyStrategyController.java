package tw.justin.stockwash.mystrategy;

import java.time.LocalDate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.api.ApiException;
import tw.justin.stockwash.api.ApiParams;
import tw.justin.stockwash.screener.ScreenerDtos;
import tw.justin.stockwash.screener.ScreenerProperties;

/** 我的策略（api.md v3）。目前只有 007-1 的快照觸發；試算端點之後加入。 */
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

    public MyStrategyController(StrategyDataService data, ScreenerProperties screener) {
        this.data = data;
        this.screener = screener;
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

    private void requireToken(String authorization) {
        ApiParams.requireToken(authorization, screener.triggerToken(), 0);
    }
}
