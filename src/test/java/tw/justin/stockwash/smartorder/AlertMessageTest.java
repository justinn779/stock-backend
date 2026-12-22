package tw.justin.stockwash.smartorder;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.schedule.KeepAliveServiceProbe;

class AlertMessageTest {

    private static final Pattern CODE = Pattern.compile("[A-Z]{2,}_[A-Z_]+|\\b(GTE|LTE|GT|LT|EQ)\\b");

    /** 每一種指標配每一種運算子，文字裡都沒有代碼。 */
    @Test
    void everyConditionIsWrittenInChinese() {
        for (IndicatorKey key : IndicatorKey.values()) {
            for (Operator operator : Operator.values()) {
                String text = AlertMessage.describe(new SmartOrderCondition(key.name(), operator.name(), "1"), "2.5");
                assertThat(text).as(key + " " + operator).startsWith(key.label())
                        .endsWith("（目前 2.5）").doesNotContain(key.name()).doesNotContain(" " + operator.name() + " ");
                assertThat(CODE.matcher(text.replace(key.label(), "")).find()).as(text).isFalse();
            }
        }
        assertThat(AlertMessage.describe(new SmartOrderCondition("PRICE_VS_MA20", "LT", "0"), "-12.5"))
                .isEqualTo("價格：目前價 - MA20 小於 0（目前 -12.5）");
        assertThat(AlertMessage.describe(new SmartOrderCondition("PRICE_LAST", "GTE", "100"), null))
                .isEqualTo("價格：目前成交價 大於或等於 100");
    }

    @Test
    void unknownConditionsHideTheirCodes() {
        assertThat(AlertMessage.describe(new SmartOrderCondition("REMOVED_KEY", "GTE", "1"), null)).isEqualTo("未知條件");
        assertThat(AlertMessage.describe(new SmartOrderCondition("PRICE_LAST", "NE", "1"), null)).isEqualTo("未知條件");
    }

    /** 有網址時呼叫公開網址的喚醒端點；沒有網址時不呼叫。 */
    @Test
    void keepAliveCallsThePublicUrl() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        CountDownLatch called = new CountDownLatch(1);
        StringBuilder path = new StringBuilder();
        server.createContext("/", exchange -> {
            path.append(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            called.countDown();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            assertThat(KeepAliveServiceProbe.ping(true, url)).isTrue();
            assertThat(called.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(path.toString()).isEqualTo("/api/health/wake");
            assertThat(KeepAliveServiceProbe.ping(true, "")).isFalse();
            assertThat(KeepAliveServiceProbe.ping(false, url)).isFalse();
            // 連不到只寫警告，不丟例外
            assertThat(KeepAliveServiceProbe.ping(true, "http://127.0.0.1:1")).isTrue();
        } finally {
            server.stop(0);
        }
    }
}
