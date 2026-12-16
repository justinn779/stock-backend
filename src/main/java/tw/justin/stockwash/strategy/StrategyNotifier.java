package tw.justin.stockwash.strategy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.smartorder.TelegramNotifierService;

/** 推播自動更換與自動退回。每日選股和每週調整結束時都會呼叫，把沒送成的一起補送。 */
@Service
public class StrategyNotifier {

    private static final Logger log = LoggerFactory.getLogger(StrategyNotifier.class);

    private final StrategyStore store;
    private final TelegramNotifierService telegram;

    public StrategyNotifier(StrategyStore store, TelegramNotifierService telegram) {
        this.store = store;
        this.telegram = telegram;
    }

    public boolean hasUnsent() {
        return !store.unsentNotifications().isEmpty();
    }

    /** 推播失敗不影響已經生效的版本。 */
    public void sendUnsent() {
        for (StrategyStore.Notification notification : store.unsentNotifications()) {
            if (!store.claimNotification(notification.id())) {
                continue;
            }
            String status = "UNCERTAIN";
            try {
                status = telegram.broadcast(notification.message()).name();
            } catch (RuntimeException e) {
                log.error("策略通知推播失敗", e);
            }
            store.setNotification(notification.id(), status);
            log.info("策略通知 {}：{}", notification.id(), status);
        }
    }
}
