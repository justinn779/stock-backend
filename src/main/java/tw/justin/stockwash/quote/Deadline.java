package tw.justin.stockwash.quote;

import java.time.Duration;
import tw.justin.stockwash.config.ExternalHttpClients;

/** 一輪抓取的時間上限。剩下的時間不夠一次請求逾時，就不再送出新的請求。 */
public final class Deadline {

    private final long endNanos;

    private Deadline(long endNanos) {
        this.endNanos = endNanos;
    }

    public static Deadline in(Duration duration) {
        return new Deadline(System.nanoTime() + duration.toNanos());
    }

    public boolean allowsRequest() {
        return endNanos - System.nanoTime() >= ExternalHttpClients.QUOTE_TIMEOUT.toNanos();
    }
}
