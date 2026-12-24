package tw.justin.stockwash.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.persistence.SmartOrderRuleRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/** 008 BE1：每天要抓的股票 = 自選股 ∪ 啟用中的個股規則。 */
class FetchTargetsTest {

    private final TrackedSymbolRepository tracked = mock(TrackedSymbolRepository.class);
    private final SmartOrderRuleRepository rules = mock(SmartOrderRuleRepository.class);
    private final FetchTargets targets = new FetchTargets(tracked, rules);

    private static SmartOrderRule rule(String scope, String market, String code, boolean active) {
        return new SmartOrderRule("r", scope, market, code, active, "[]", "[]", "AND", 1, Instant.EPOCH);
    }

    @Test
    void ruleStocksOutsideTheWatchlistAreFetched() {
        when(tracked.findByMarketOrderByCodeAsc("TW"))
                .thenReturn(List.of(new TrackedSymbol("2330", "TW", "台積電", null, Instant.EPOCH)));
        when(tracked.findByMarketOrderByCodeAsc("US")).thenReturn(List.of());
        // findByActiveTrue 只回啟用中的；停用或刪除的規則不會出現
        when(rules.findByActiveTrue()).thenReturn(List.of(rule("STOCK", "TW", "0050", true),
                rule("STOCK", "TW", "2330", true), rule("STOCK", "us", " aapl ", true), rule("MARKET", "TW", null, true),
                rule("STOCK", "TW", "", true)));
        assertThat(targets.codes("TW")).containsExactly("0050", "2330");
        assertThat(targets.codes("US")).containsExactly("AAPL");
        assertThat(targets.ruleCodes("TW")).containsExactly("0050", "2330");
    }

    @Test
    void stoppedOrDeletedRulesAreNotFetched() {
        when(tracked.findByMarketOrderByCodeAsc("TW")).thenReturn(List.of());
        when(rules.findByActiveTrue()).thenReturn(List.of());
        assertThat(targets.codes("TW")).isEmpty();
        assertThat(FetchTargets.isStockRule(rule("STOCK", "TW", "0050", false))).isFalse();
        assertThat(FetchTargets.isStockRule(rule("STOCK", "TW", "0050", true))).isTrue();
        assertThat(FetchTargets.isStockRule(rule("MARKET", "TW", null, true))).isFalse();
    }
}
