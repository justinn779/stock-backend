package tw.justin.stockwash.strategy;

import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 手動變更：選擇版本、開關自動更換。不推播，下一份清單開始生效。 */
@Service
public class StrategyService {

    private static final Logger log = LoggerFactory.getLogger(StrategyService.class);

    private final StrategyStore store;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public StrategyService(StrategyStore store, TransactionTemplate transaction, Clock clock) {
        this.store = store;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** 已經是目前版本時不新增紀錄。版本必須存在。 */
    public void activate(String version) {
        transaction.executeWithoutResult(tx -> {
            store.lockSettings();
            String active = store.active().version();
            if (!active.equals(version)) {
                store.activate(version, active, StrategyStore.Source.MANUAL, null, Instant.now(clock));
                log.info("手動把策略從 {} 換成 {}", active, version);
            }
        });
    }

    public void setAutoUpdate(boolean enabled) {
        transaction.executeWithoutResult(tx -> {
            if (store.lockSettings() != enabled) {
                store.setAutoUpdate(enabled);
                log.info("自動更換策略：{}", enabled ? "開啟" : "關閉");
            }
        });
    }
}
