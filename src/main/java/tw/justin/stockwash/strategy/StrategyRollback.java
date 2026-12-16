package tw.justin.stockwash.strategy;

import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tw.justin.stockwash.screener.ScreenerDtos;
import tw.justin.stockwash.screener.ScreenerQueryService;

/** 自動換上的版本累積足夠的實際結果後，如果不如對照組就退回前一版。手動選的版本不處理。 */
@Service
public class StrategyRollback {

    private static final Logger log = LoggerFactory.getLogger(StrategyRollback.class);

    private final StrategyStore store;
    private final ScreenerQueryService performance;
    private final StrategyProperties properties;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public StrategyRollback(StrategyStore store, ScreenerQueryService performance, StrategyProperties properties,
            TransactionTemplate transaction, Clock clock) {
        this.store = store;
        this.performance = performance;
        this.properties = properties;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** 每日選股前檢查。失敗時沿用目前版本，不影響選股。 */
    public void check() {
        try {
            transaction.executeWithoutResult(tx -> checkLocked());
        } catch (RuntimeException e) {
            log.error("檢查自動退回失敗，沿用目前的策略版本", e);
        }
    }

    private void checkLocked() {
        boolean enabled = store.lockSettings();
        StrategyStore.Activation active = store.active();
        if (!enabled || active.source() != StrategyStore.Source.AUTO_ADOPT) {
            return;
        }
        ScreenerDtos.Stats live = performance.summarySince(active.version(), active.activatedAt());
        log.info("策略 {} 的實際結果 {} 筆：{}%，對照組 {}%", active.version(), live.dailyHitSample(), live.dailyHitRate(),
                live.controlHitRate());
        if (!shouldRollBack(live, properties.rollbackMinResults())) {
            return;
        }
        StrategyStore.Version from = store.version(active.version()).orElseThrow();
        StrategyStore.Version to = store.version(active.previousVersion()).orElseThrow();
        store.activate(to.version(), from.version(), StrategyStore.Source.AUTO_ROLLBACK,
                StrategyTexts.rolledBack(from, to, live), Instant.now(clock));
        log.warn("策略 {} 的實際結果低於對照組，退回 {}", from.version(), to.version());
    }

    static boolean shouldRollBack(ScreenerDtos.Stats live, int minResults) {
        return live.dailyHitSample() >= minResults && live.dailyHitRate() != null && live.controlHitRate() != null
                && live.dailyHitRate().compareTo(live.controlHitRate()) < 0;
    }
}
