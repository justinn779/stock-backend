package tw.justin.stockwash.mystrategy;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.api.ApiParams;
import tw.justin.stockwash.screener.ScreenerProperties;
import tw.justin.stockwash.strategy.StrategyProperties;

/** 我的策略（api.md v3）：007-3 總覽首頁用的今天的選股與範本。 */
@RestController
@RequestMapping("/api/my-strategy")
public class MyStrategyOverviewController {

    /** 和「策略」的管理憑證相同的最短長度。 */
    private static final int MIN_ADMIN_TOKEN_LENGTH = 32;

    private final PicksService picks;
    private final TemplateService templates;
    private final StrategyProperties strategy;
    private final ScreenerProperties screener;

    public MyStrategyOverviewController(PicksService picks, TemplateService templates, StrategyProperties strategy,
            ScreenerProperties screener) {
        this.picks = picks;
        this.templates = templates;
        this.strategy = strategy;
        this.screener = screener;
    }

    @PostMapping("/picks")
    public PicksService.Picks picks(@RequestBody(required = false) String body) {
        return picks.picks(body);
    }

    @GetMapping("/templates")
    public TemplateService.TemplateList templates() {
        return templates.list();
    }

    @PostMapping("/templates")
    public TemplateService.TemplateList replaceTemplates(@RequestBody(required = false) String body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireAdmin(authorization);
        return templates.replace(body);
    }

    /** 和 {@code StrategyController} 相同：管理憑證和觸發憑證設成一樣時當作沒有設定。 */
    private void requireAdmin(String authorization) {
        String admin = strategy.adminToken();
        boolean separate = admin != null && (screener.triggerToken() == null
                || !admin.strip().equals(screener.triggerToken().strip()));
        ApiParams.requireToken(authorization, separate ? admin : null, MIN_ADMIN_TOKEN_LENGTH);
    }
}
