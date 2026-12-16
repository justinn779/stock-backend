package tw.justin.stockwash.market;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 抓取與寫入台股市場資料的鎖：對來源的請求依序送出，同一份資料不會同時寫兩次。
 * 背景工作等待重試時會一直持有它，可能長達數分鐘，所以網頁的更新只短暫等待，拿不到就略過。
 */
@Component
public class MarketLock {

    private static final Logger log = LoggerFactory.getLogger(MarketLock.class);
    private static final Duration WEB_WAIT = Duration.ofSeconds(3);

    /** 網頁請求在期限內等不到鎖。 */
    private static final class BusyException extends RuntimeException {
        BusyException() {
            super("背景工作正在更新市場資料");
        }
    }

    /** 公平鎖：背景工作連續處理很多天時，等待中的人也輪得到。 */
    private final ReentrantLock lock = new ReentrantLock(true);
    /** 這個執行緒還可以等多久。沒有值代表等到拿到為止。 */
    private final ThreadLocal<Long> remainingNanos = new ThreadLocal<>();

    public <T> T call(Supplier<T> work) {
        acquire();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    public void run(Runnable work) {
        call(() -> {
            work.run();
            return null;
        });
    }

    /**
     * 給有人在等回應的請求用：裡面所有步驟加起來最多等 3 秒，等不到就放棄剩下的步驟。
     *
     * @return false 代表沒有全部做完，呼叫端應該直接使用資料庫已有的資料
     */
    public boolean runBriefly(Runnable work) {
        remainingNanos.set(WEB_WAIT.toNanos());
        try {
            work.run();
            return true;
        } catch (BusyException e) {
            log.info("{}，這次略過抓取", e.getMessage());
            return false;
        } finally {
            remainingNanos.remove();
        }
    }

    private void acquire() {
        Long remaining = remainingNanos.get();
        if (remaining == null || lock.isHeldByCurrentThread()) {
            lock.lock();
            return;
        }
        long start = System.nanoTime();
        try {
            if (!lock.tryLock(remaining, TimeUnit.NANOSECONDS)) {
                throw new BusyException();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        remainingNanos.set(Math.max(0, remaining - (System.nanoTime() - start)));
    }
}
