package tw.justin.stockwash.job;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 在背景執行、同時只能有一個的工作：拿鎖、定時更新心跳、結束時放掉鎖。 */
public final class ExclusiveJob {

    private static final Logger log = LoggerFactory.getLogger(ExclusiveJob.class);
    private static final int HEARTBEAT_SECONDS = 30;
    private static final int LOCK_ATTEMPTS = 100;

    /** 鎖被別人接手，或服務正在關閉。 */
    private static final class LockLostException extends RuntimeException {
        LockLostException() {
            super("已失去執行權");
        }
    }

    private final String name;
    private final int lock;
    private final JobLockStore locks;
    private final Duration staleAfter;
    private final ExecutorService worker;
    private final ScheduledExecutorService heartbeats;
    private volatile String currentOwner;
    private volatile boolean stopping;

    public ExclusiveJob(String name, int lock, JobLockStore locks, Duration staleAfter) {
        this.name = name;
        this.lock = lock;
        this.locks = locks;
        this.staleAfter = staleAfter;
        this.worker = Executors.newSingleThreadExecutor(r -> daemon(r, name));
        this.heartbeats = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, name + "-heartbeat"));
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    /** 持有鎖的期間。 */
    public final class Session {
        private final String owner;
        private boolean launched;

        private Session(String owner) {
            this.owner = owner;
        }

        /** 公布執行編號並開始背景工作。沒有呼叫的話，鎖會立刻放掉。 */
        public void launch(long runId, Runnable work) {
            locks.announce(lock, owner, runId);
            launched = true;
            worker.execute(() -> execute(owner, runId, work));
        }

        /** 鎖被別人接手時丟出例外。在交易裡呼叫會鎖住那一列，別人就不可能同時接手。 */
        public void alive() {
            if (!locks.heartbeat(lock, owner)) {
                throw new LockLostException();
            }
        }
    }

    /**
     * @param onAcquired 拿到鎖之後呼叫
     * @param onRunning  別人正在執行，參數是它的編號。回傳空值代表它剛結束，再試一次
     */
    public <T> T start(Function<Session, T> onAcquired, LongFunction<Optional<T>> onRunning) {
        Session session = new Session(UUID.randomUUID().toString());
        for (int i = 0; !locks.tryLock(lock, session.owner, staleAfter); i++) {
            OptionalLong running = locks.runningId(lock);
            Optional<T> result = running.isPresent() ? onRunning.apply(running.getAsLong()) : Optional.empty();
            if (result.isPresent()) {
                return result.get();
            }
            if (i == LOCK_ATTEMPTS) {
                throw new IllegalStateException("有其他工作持有鎖，但一直沒有公布執行編號");
            }
            pause(); // 另一個觸發剛拿到鎖、還沒公布編號，或剛結束還沒放掉鎖
        }
        try {
            return onAcquired.apply(session);
        } finally {
            if (!session.launched) {
                locks.unlock(lock, session.owner);
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void execute(String owner, long runId, Runnable work) {
        currentOwner = owner;
        ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(() -> beat(owner), HEARTBEAT_SECONDS,
                HEARTBEAT_SECONDS, TimeUnit.SECONDS);
        try {
            work.run();
        } catch (LockLostException e) {
            log.warn("{} 停止（執行編號 {}）：{}", name, runId, e.getMessage());
        } finally {
            heartbeat.cancel(false);
            currentOwner = null;
            if (!stopping) {
                locks.unlock(lock, owner);
            }
        }
    }

    private void beat(String owner) {
        try {
            locks.heartbeat(lock, owner);
        } catch (RuntimeException e) {
            log.warn("心跳更新失敗：{}", e.getMessage()); // 丟出例外會讓之後的心跳都停止
        }
    }

    public boolean stopping() {
        return stopping;
    }

    public static boolean isLockLost(Throwable e) {
        return e instanceof LockLostException;
    }

    /** 正常關閉時立刻放掉鎖，下一個實例不必等 10 分鐘。 */
    public void shutdown() {
        stopping = true;
        String owner = currentOwner;
        if (owner != null) {
            log.warn("服務關閉，{} 中斷，下次觸發會從已存好的進度繼續", name);
            locks.unlock(lock, owner);
        }
        heartbeats.shutdownNow();
        worker.shutdownNow();
    }
}
