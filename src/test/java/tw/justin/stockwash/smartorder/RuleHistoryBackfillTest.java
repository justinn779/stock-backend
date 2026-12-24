package tw.justin.stockwash.smartorder;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.price.PriceIngestionService;
import tw.justin.stockwash.price.UsPriceIngestionService;

/** 008 BE1：存規則時，還沒有足夠日線的那一檔在背景補歷史。 */
class RuleHistoryBackfillTest {

    private final PriceHistoryRepository prices = mock(PriceHistoryRepository.class);
    private final PriceIngestionService tw = mock(PriceIngestionService.class);
    private final UsPriceIngestionService us = mock(UsPriceIngestionService.class);
    private final RuleHistoryBackfill backfill = new RuleHistoryBackfill(prices, tw, us);

    private static SmartOrderRule rule(String scope, String market, String code, boolean active) {
        return new SmartOrderRule("r", scope, market, code, active, "[]", "[]", "AND", 1, Instant.EPOCH);
    }

    @Test
    void backfillsEachMarketFromItsOwnSource() {
        when(prices.findTop180ByCodeOrderByTradeDateDesc(anyString())).thenReturn(List.of());
        backfill.onSaved(rule("STOCK", "us", "zzzz", true));
        backfill.onSaved(rule("STOCK", "TW", "00878", true));
        verify(us, timeout(5000)).backfillHistory("ZZZZ");
        verify(tw, timeout(5000)).backfillHistory("00878");
        backfill.shutdown();
    }

    @Test
    void skipsWhenHistoryIsEnoughOrTheRuleIsNotAStockRule() throws Exception {
        PriceHistory row = mock(PriceHistory.class);
        when(prices.findTop180ByCodeOrderByTradeDateDesc("2330"))
                .thenReturn(Collections.nCopies(RuleHistoryBackfill.ENOUGH_DAYS, row));
        backfill.onSaved(rule("STOCK", "TW", "2330", true));
        backfill.onSaved(rule("STOCK", "TW", "2454", false));
        backfill.onSaved(rule("MARKET", "TW", null, true));
        Thread.sleep(300);
        verify(tw, never()).backfillHistory(anyString());
        verify(us, never()).backfillHistory(anyString());
        verify(prices, never()).findTop180ByCodeOrderByTradeDateDesc("2454");
        backfill.shutdown();
    }
}
