package tw.justin.stockwash.strategy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.api.ApiException;
import tw.justin.stockwash.api.ApiParams;
import tw.justin.stockwash.screener.ScreenerProperties;

/**
 * 選股策略。會改變設定的介面用管理憑證，觸發與查詢執行用觸發憑證，兩者不能互相代替。
 * body 先收字串，沒有憑證的請求才會先得到 401。
 */
@RestController
@RequestMapping("/api/strategy")
public class StrategyController {

    private static final int MIN_ADMIN_TOKEN_LENGTH = 32;

    private final StrategyService service;
    private final StrategyQueryService queries;
    private final StrategyStore store;
    private final TuningRunService runs;
    private final StrategyProperties properties;
    private final ScreenerProperties screener;
    private final ObjectMapper json = new ObjectMapper();

    public StrategyController(StrategyService service, StrategyQueryService queries, StrategyStore store,
            TuningRunService runs, StrategyProperties properties, ScreenerProperties screener) {
        this.service = service;
        this.queries = queries;
        this.store = store;
        this.runs = runs;
        this.properties = properties;
        this.screener = screener;
    }

    @GetMapping
    public StrategyDtos.Overview overview() {
        return queries.overview();
    }

    @PostMapping("/active")
    public StrategyDtos.Overview activate(@RequestBody(required = false) String body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireAdmin(authorization);
        JsonNode version = field(body, "version");
        if (!version.isTextual()) {
            throw ApiException.invalid("version 必須是字串");
        }
        if (store.version(version.textValue()).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "VERSION_NOT_FOUND", "查無這個策略版本");
        }
        service.activate(version.textValue());
        return queries.overview();
    }

    @PostMapping("/auto-update")
    public StrategyDtos.Overview setAutoUpdate(@RequestBody(required = false) String body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireAdmin(authorization);
        JsonNode enabled = field(body, "enabled");
        if (!enabled.isBoolean()) {
            throw ApiException.invalid("enabled 必須是 true 或 false");
        }
        service.setAutoUpdate(enabled.booleanValue());
        return queries.overview();
    }

    @GetMapping("/tuning-runs")
    public List<StrategyDtos.Run> runs(@RequestParam(defaultValue = "12") String limit) {
        return queries.runs(ApiParams.integer("limit", limit, 1, 50));
    }

    @PostMapping("/tuning-runs")
    public ResponseEntity<StrategyDtos.Run> trigger(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireTrigger(authorization);
        TuningRunService.Trigger trigger = runs.trigger().orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                "SCREENER_PRIORITY", "現在是每日選股的時段，或每日選股正在執行，請稍後再試"));
        return ResponseEntity.status(trigger.active() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(queries.toResponse(trigger.run()));
    }

    @GetMapping("/tuning-runs/{id}")
    public StrategyDtos.Run run(@PathVariable String id,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireTrigger(authorization);
        return queries.run(ApiParams.id(id)).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "RUN_NOT_FOUND", "查無這筆執行紀錄"));
    }

    @GetMapping("/tuning-runs/{id}/trades")
    public StrategyDtos.TradePage trades(@PathVariable String id, @RequestParam(required = false) String subject,
            @RequestParam(required = false) String dataDate, @RequestParam(defaultValue = "0") String page,
            @RequestParam(defaultValue = "200") String size,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireTrigger(authorization);
        TuningRunStore.TradeFilter filter = new TuningRunStore.TradeFilter(
                ApiParams.option("subject", subject, TuningRunStore.Subject.class),
                ApiParams.date("dataDate", dataDate));
        return queries.trades(ApiParams.id(id), filter, ApiParams.integer("page", page, 0, Integer.MAX_VALUE),
                ApiParams.integer("size", size, 1, 1000)).orElseThrow(
                        () -> new ApiException(HttpStatus.NOT_FOUND, "TRADES_NOT_FOUND", "這次執行沒有保留逐筆明細"));
    }

    private void requireTrigger(String authorization) {
        ApiParams.requireToken(authorization, screener.triggerToken(), 0);
    }

    private void requireAdmin(String authorization) {
        String admin = properties.adminToken();
        // 兩個憑證設成一樣時，觸發憑證就能變更設定，所以當作沒有設定
        boolean separate = admin != null && (screener.triggerToken() == null
                || !admin.strip().equals(screener.triggerToken().strip()));
        ApiParams.requireToken(authorization, separate ? admin : null, MIN_ADMIN_TOKEN_LENGTH);
    }

    private JsonNode field(String body, String name) {
        if (body == null || body.isBlank()) {
            return MissingNode.getInstance();
        }
        try {
            return json.readTree(body).path(name);
        } catch (JsonProcessingException e) {
            throw ApiException.invalid("body 必須是 JSON");
        }
    }
}
