package tw.justin.stockwash.mystrategy;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.http.HttpStatus;

/**
 * 試算次數限制：每個 IP 每分鐘、每小時，加上全站每小時。IP 只留在記憶體，不寫紀錄檔。
 * 已有結果的試算不計次（由呼叫端決定要不要呼叫）。
 */
public final class TrialRateLimiter {

    private static final long MINUTE = 60_000_000_000L;
    private static final long HOUR = 60 * MINUTE;

    private final int perMinute;
    private final int perHour;
    private final int globalPerHour;
    private final LongSupplier nanos;
    private final Map<String, Deque<Long>> byIp = new HashMap<>();
    private final Deque<Long> global = new ArrayDeque<>();

    public TrialRateLimiter(int perMinute, int perHour, int globalPerHour, LongSupplier nanos) {
        this.perMinute = perMinute;
        this.perHour = perHour;
        this.globalPerHour = globalPerHour;
        this.nanos = nanos;
    }

    /** 超過就丟出 429 {@code RATE_LIMITED}，沒有超過就記一次。 */
    public synchronized void acquire(String ip) {
        long now = nanos.getAsLong();
        prune(global, now);
        for (Iterator<Map.Entry<String, Deque<Long>>> it = byIp.entrySet().iterator(); it.hasNext();) {
            Deque<Long> times = it.next().getValue();
            prune(times, now);
            if (times.isEmpty()) {
                it.remove();
            }
        }
        Deque<Long> times = byIp.computeIfAbsent(ip, k -> new ArrayDeque<>());
        long lastMinute = times.stream().filter(t -> now - t < MINUTE).count();
        if (lastMinute >= perMinute) {
            long oldest = times.stream().filter(t -> now - t < MINUTE).findFirst().orElse(now);
            throw limited("這一分鐘試算太多次了，請稍後再試", MINUTE - (now - oldest));
        }
        if (times.size() >= perHour) {
            throw limited("這一小時試算太多次了，請稍後再試", HOUR - (now - times.peekFirst()));
        }
        if (global.size() >= globalPerHour) {
            throw limited("目前使用的人太多，請稍後再試", HOUR - (now - global.peekFirst()));
        }
        times.addLast(now);
        global.addLast(now);
    }

    private static void prune(Deque<Long> times, long now) {
        while (!times.isEmpty() && now - times.peekFirst() >= HOUR) {
            times.removeFirst();
        }
    }

    private static RetryLaterException limited(String message, long nanosLeft) {
        return new RetryLaterException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", message,
                (nanosLeft + 999_999_999L) / 1_000_000_000L);
    }
}
