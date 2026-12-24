package tw.justin.stockwash.market;

import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.springframework.stereotype.Component;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.persistence.SmartOrderRuleRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 每天要抓資料的股票（008 BE1）：自選股，加上啟用中、範圍是個股的條件通知規則的股票。
 * 規則停用或刪除後就不在清單裡，已抓的資料不刪。網頁顯示的自選股清單仍只讀 {@code tracked_symbol}。
 */
@Component
public class FetchTargets {

    private final TrackedSymbolRepository tracked;
    private final SmartOrderRuleRepository rules;

    public FetchTargets(TrackedSymbolRepository tracked, SmartOrderRuleRepository rules) {
        this.tracked = tracked;
        this.rules = rules;
    }

    /** 由小到大、不重複。 */
    public List<String> codes(String market) {
        TreeSet<String> codes = new TreeSet<>();
        tracked.findByMarketOrderByCodeAsc(market).stream().map(TrackedSymbol::getCode).forEach(codes::add);
        codes.addAll(ruleCodes(market));
        return List.copyOf(codes);
    }

    /** 啟用中的個股規則的股票。 */
    public List<String> ruleCodes(String market) {
        TreeSet<String> codes = new TreeSet<>();
        for (SmartOrderRule rule : rules.findByActiveTrue()) {
            if (isStockRule(rule) && market.equalsIgnoreCase(rule.getMarket())) {
                codes.add(rule.getCode().trim().toUpperCase(Locale.ROOT));
            }
        }
        return List.copyOf(codes);
    }

    public static boolean isStockRule(SmartOrderRule rule) {
        return rule.isActive() && "STOCK".equalsIgnoreCase(rule.getScope()) && rule.getMarket() != null
                && rule.getCode() != null && !rule.getCode().isBlank();
    }
}
