package tw.justin.stockwash.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.SourceProperties;

/** 用本機伺服器重現來源回應到一半出問題的情況。 */
class MarketHttpClientTest {

    private static final byte[] OK = "{\"stat\":\"ok\"}".getBytes(StandardCharsets.UTF_8);

    private final AtomicInteger requests = new AtomicInteger();
    private final CountDownLatch testFinished = new CountDownLatch(1);
    private final ExecutorService serverThreads = Executors.newCachedThreadPool();
    private HttpServer server;
    /** 前幾次請求要壞掉，之後正常。 */
    private int brokenRequests;
    private boolean stall;
    /** 大於 0 時，整個回應要這麼多秒才送完。 */
    private int slowSeconds;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(serverThreads);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        testFinished.countDown();
        server.stop(0);
        serverThreads.shutdownNow();
    }

    /** 每半秒送一點，一直有資料，但整個回應要 slowSeconds 秒才送完。 */
    private void sendSlowly(HttpExchange exchange) throws IOException {
        exchange.sendResponseHeaders(200, slowSeconds * 2L);
        for (int i = 0; i < slowSeconds * 2; i++) {
            try {
                TimeUnit.MILLISECONDS.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            exchange.getResponseBody().write('x');
            exchange.getResponseBody().flush();
        }
        exchange.close();
    }

    private void handle(HttpExchange exchange) throws IOException {
        int request = requests.incrementAndGet();
        if (slowSeconds > 0) {
            sendSlowly(exchange);
            return;
        }
        if (request > brokenRequests) {
            exchange.sendResponseHeaders(200, OK.length);
            exchange.getResponseBody().write(OK);
            exchange.close();
            return;
        }
        // 只送出壓縮內容的前半，然後停住不動（逾時）或直接斷線
        byte[] random = new byte[200_000];
        new Random(1).nextBytes(random);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(random);
        }
        byte[] body = compressed.toByteArray();
        exchange.getResponseHeaders().set("Content-Encoding", "gzip");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(Arrays.copyOf(body, body.length / 2));
        exchange.getResponseBody().flush();
        if (stall) {
            try {
                testFinished.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        exchange.close();
    }

    private MarketHttpClient client(List<Duration> retryDelays, List<Duration> shortRetryDelays) {
        SourceProperties sources = sources(retryDelays, shortRetryDelays);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build());
        factory.setReadTimeout(Duration.ofMillis(500));
        return new MarketHttpClient(
                sources, new MarketLock(), RestClient.builder().requestFactory(factory),
                RestClient.builder().requestFactory(factory));
    }

    private SourceProperties sources(List<Duration> retryDelays, List<Duration> shortRetryDelays) {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        return new SourceProperties(url, url, url, url, url, url, Duration.ZERO, Duration.ofSeconds(30),
                Duration.ofSeconds(90), retryDelays, shortRetryDelays);
    }

    /** 櫃買中心傳到美國東岸要超過 15 秒：網頁照舊放棄，背景工作要收得完。使用正式環境的逾時。 */
    @Test
    void backgroundWorkAcceptsSlowResponses() throws Exception {
        slowSeconds = 18;
        MarketHttpClient web = new MarketHttpClient(sources(noWait(0), noWait(0)), new MarketLock());
        MarketHttpClient background = new MarketHttpClient(sources(noWait(0), noWait(0)), new MarketLock());
        CompletableFuture<byte[]> body = CompletableFuture.supplyAsync(
                () -> background.patiently(() -> background.tpex(MarketSource.TPEX_PRICE, "/x")));
        long start = System.nanoTime();
        assertFails(() -> web.tpex(MarketSource.TPEX_PRICE, "/x"));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(17));
        assertThat(body.get(30, TimeUnit.SECONDS)).hasSize(slowSeconds * 2);
        assertThat(requests).hasValue(2);
    }

    private static List<Duration> noWait(int retries) {
        return java.util.Collections.nCopies(retries, Duration.ZERO);
    }

    @Test
    void retriesWhenBodyStallsUntilTimeout() {
        stall = true;
        brokenRequests = 2;
        assertThat(client(noWait(2), noWait(2)).tpex(MarketSource.TPEX_PRICE, "/x")).isEqualTo(OK);
        assertThat(requests).hasValue(3);
    }

    @Test
    void retriesWhenConnectionDropsInTheMiddle() {
        brokenRequests = 1;
        assertThat(client(noWait(2), noWait(2)).tpex(MarketSource.TPEX_PRICE, "/x")).isEqualTo(OK);
        assertThat(requests).hasValue(2);
    }

    @Test
    void reportsSourceAfterLastRetry() {
        brokenRequests = Integer.MAX_VALUE;
        assertFails(() -> client(noWait(5), noWait(1)).tpex(MarketSource.TPEX_PRICE, "/x"));
        assertThat(requests).as("網頁與盤後排程用短的重試").hasValue(2);

        requests.set(0);
        MarketHttpClient client = client(noWait(5), noWait(1));
        assertFails(() -> client.patiently(() -> client.tpex(MarketSource.TPEX_PRICE, "/x")));
        assertThat(requests).as("每日篩選用久的重試").hasValue(6);

        requests.set(0);
        assertFails(() -> client.tpex(MarketSource.TPEX_PRICE, "/x"));
        assertThat(requests).as("離開範圍後恢復").hasValue(2);
    }

    /** 004 BE13：背景工作等待重試時，網頁的更新要在幾秒內放棄，排程則要等到拿得到為止。 */
    @Test
    void webRefreshGivesUpWhileBackgroundWorkWaitsForRetry() throws Exception {
        MarketLock lock = new MarketLock();
        java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread background = new Thread(() -> lock.run(() -> {
            held.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        background.start();
        held.await();
        java.util.concurrent.atomic.AtomicInteger steps = new java.util.concurrent.atomic.AtomicInteger();
        long start = System.nanoTime();
        boolean done = lock.runBriefly(() -> {
            for (int i = 0; i < 5; i++) {
                lock.run(steps::incrementAndGet);
            }
        });
        assertThat(done).isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(6));

        Thread scheduled = new Thread(() -> lock.run(steps::incrementAndGet));
        scheduled.start();
        scheduled.join(500);
        assertThat(steps).as("排程還在等").hasValue(0);
        release.countDown();
        scheduled.join(5000);
        assertThat(steps).hasValue(1);
        background.join(5000);
    }

    @Test
    void cancellationStopsWaitingForRetry() {
        brokenRequests = Integer.MAX_VALUE;
        MarketHttpClient client = client(List.of(Duration.ofMinutes(5)), noWait(1));
        long start = System.nanoTime();
        assertThatThrownBy(() -> client.patiently(() -> client.tpex(MarketSource.TPEX_PRICE, "/x"),
                () -> requests.get() > 0)).isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        assertThat(requests).hasValue(1);
    }

    private static void assertFails(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(SourceException.class, e -> {
            assertThat(e.kind()).isEqualTo(SourceException.Kind.FAILED);
            assertThat(e.source()).isEqualTo(MarketSource.TPEX_PRICE);
        });
    }

    @Test
    void interruptWhileReadingStopsWithoutRetry() throws Exception {
        stall = true;
        assertInterruptStops(noWait(5), 200);
    }

    @Test
    void interruptWhileWaitingStopsWithoutRetry() throws Exception {
        assertInterruptStops(List.of(Duration.ofMinutes(5)), 1500);
    }

    private void assertInterruptStops(List<Duration> delays, long interruptAfterMillis) throws Exception {
        brokenRequests = Integer.MAX_VALUE;
        MarketHttpClient client = client(delays, delays);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                client.tpex(MarketSource.TPEX_PRICE, "/x");
            } catch (Throwable e) {
                thrown.set(e);
            }
        });
        thread.start();
        while (requests.get() == 0) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        TimeUnit.MILLISECONDS.sleep(interruptAfterMillis);
        thread.interrupt();
        if (stall) {
            client.stop(); // 讀取途中的中斷會被 JDK 吞掉，服務關閉時靠這個停下來
        }
        thread.join(5000);
        assertThat(thread.isAlive()).isFalse();
        assertThat(thrown.get()).isInstanceOf(IllegalStateException.class).hasMessageContaining("中斷");
        assertThat(requests).hasValue(1);
    }
}
