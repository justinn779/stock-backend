package tw.justin.stockwash.screener;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.api.ApiException;
import tw.justin.stockwash.api.ApiParams;

/** 每日訊號篩選。參數一律收字串，由 {@link ApiParams} 檢查。 */
@RestController
@RequestMapping("/api/screener")
public class ScreenerController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ScreenerQueryService queryService;
    private final ScreenerRunService runService;
    private final ScreenerProperties properties;

    public ScreenerController(ScreenerQueryService queryService, ScreenerRunService runService,
            ScreenerProperties properties) {
        this.queryService = queryService;
        this.runService = runService;
        this.properties = properties;
    }

    @GetMapping("/signals")
    public ScreenerDtos.SignalList signals(@RequestParam(required = false) String date) {
        return queryService.signals(ApiParams.date("date", date)).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "SIGNALS_NOT_FOUND", "這一天沒有篩選結果"));
    }

    @GetMapping("/predictions")
    public ScreenerDtos.PredictionPage predictions(@RequestParam(required = false) String direction,
            @RequestParam(required = false) String strategyVersion, @RequestParam(defaultValue = "0") String page,
            @RequestParam(defaultValue = "30") String size) {
        return queryService.predictions(ApiParams.option("direction", direction, Direction.class), ApiParams.blankToNull(strategyVersion),
                ApiParams.integer("page", page, 0, Integer.MAX_VALUE), ApiParams.integer("size", size, 1, MAX_PAGE_SIZE));
    }

    @GetMapping("/performance")
    public ScreenerDtos.Performance performance(@RequestParam(required = false) String direction,
            @RequestParam(required = false) String strategyVersion) {
        return queryService.performance(ApiParams.option("direction", direction, Direction.class), ApiParams.blankToNull(strategyVersion));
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
        return queryService.run(ApiParams.id(id)).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "RUN_NOT_FOUND", "查無這筆執行紀錄"));
    }

    private void requireToken(String authorization) {
        ApiParams.requireToken(authorization, properties.triggerToken(), 0);
    }
}
