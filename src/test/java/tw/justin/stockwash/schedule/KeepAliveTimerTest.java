package tw.justin.stockwash.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 2026-12-24 停機：06:30 美股日資料在 Spring 唯一的排程執行緒上同步跑，自我喚醒排在後面叫不出去，
 * Render 15 分鐘沒有外部請求就停掉服務。這裡把「20 分鐘、每 10 分鐘」縮成「4 秒、每 0.2 秒」：
 * 排程執行緒被佔住的這段時間，喚醒仍要照常呼叫。
 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:keepalive-timer;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false", "stockwash.keepalive.interval=PT0.2S" })
class KeepAliveTimerTest {

    private static final HttpServer SERVER = start();
    /** 每次被呼叫的時間（nanoTime）。 */
    private static final List<Long> CALLS = new CopyOnWriteArrayList<>();

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext(KeepAliveService.PATH, exchange -> {
                CALLS.add(System.nanoTime());
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void keepAliveUrl(DynamicPropertyRegistry registry) {
        registry.add("stockwash.keepalive.url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        SERVER.stop(0);
    }

    @Autowired
    TaskScheduler scheduler;

    @Test
    void wakesWhileTheSchedulingThreadIsBusy() throws Exception {
        CountDownLatch blocking = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        String[] thread = new String[1];
        // 和美股日資料一樣，佔住 Spring 的排程執行緒
        scheduler.schedule(() -> {
            thread[0] = Thread.currentThread().getName();
            blocking.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, java.time.Instant.now());
        try {
            assertThat(blocking.await(10, TimeUnit.SECONDS)).isTrue();
            long from = System.nanoTime();
            Thread.sleep(4_000);
            long to = System.nanoTime();
            List<Long> during = CALLS.stream().filter(t -> t >= from && t <= to).toList();
            // 4 秒、每 0.2 秒應有約 20 次；留空間給慢的 CI，至少 10 次，而且任兩次間隔不超過 1 秒（間隔的 5 倍）
            assertThat(during).hasSizeGreaterThanOrEqualTo(10);
            long previous = from;
            for (long t : during) {
                assertThat(TimeUnit.NANOSECONDS.toMillis(t - previous)).isLessThan(1_000);
                previous = t;
            }
            assertThat(TimeUnit.NANOSECONDS.toMillis(to - previous)).isLessThan(1_000);
        } finally {
            release.countDown();
        }
        assertThat(thread[0]).startsWith("scheduling-");
    }
}
