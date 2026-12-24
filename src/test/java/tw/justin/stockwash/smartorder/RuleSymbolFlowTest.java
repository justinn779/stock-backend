package tw.justin.stockwash.smartorder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tw.justin.stockwash.market.FetchTargets;
import tw.justin.stockwash.price.UsPriceIngestionService;

/**
 * 008 BE1：自選股以外的股票規則。新增後背景補歷史日線，均線與 RSI 當天就有值；
 * 每天的美股抓取包含它，規則停用或刪除後不再抓。只有 Yahoo 是假的。
 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:rulesymbols;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
@AutoConfigureMockMvc
class RuleSymbolFlowTest {

    private static final List<String> YAHOO_CALLS = new CopyOnWriteArrayList<>();
    private static final HttpServer YAHOO = start();

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/v8/finance/chart/", exchange -> {
                String symbol = exchange.getRequestURI().getPath().replace("/v8/finance/chart/", "");
                YAHOO_CALLS.add(symbol);
                byte[] body = chart(40).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 40 個交易日，收盤價有漲有跌，算得出 20 日均線和 RSI(14)。 */
    private static String chart(int days) {
        StringBuilder ts = new StringBuilder();
        StringBuilder close = new StringBuilder();
        LocalDate day = LocalDate.of(2026, 10, 1);
        for (int i = 0; i < days; i++) {
            if (i > 0) {
                ts.append(',');
                close.append(',');
            }
            ts.append(day.plusDays(i).atTime(16, 0).atZone(ZoneId.of("America/New_York")).toEpochSecond());
            close.append(100 + (i % 5) * 2 - (i % 3));
        }
        String c = close.toString();
        return "{\"chart\":{\"result\":[{\"timestamp\":[" + ts + "],\"indicators\":{\"quote\":[{\"open\":[" + c
                + "],\"high\":[" + c + "],\"low\":[" + c + "],\"close\":[" + c + "],\"volume\":["
                + "1000,".repeat(days - 1) + "1000]}]}}]}}";
    }

    @DynamicPropertySource
    static void yahoo(DynamicPropertyRegistry registry) {
        registry.add("stockwash.sources.yahoo-base-url", () -> "http://127.0.0.1:" + YAHOO.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        YAHOO.stop(0);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FetchTargets targets;
    @Autowired
    private UsPriceIngestionService usPrices;

    @BeforeEach
    void clean() {
        for (String table : List.of("price_history", "smart_order_trigger_log", "smart_order_rule", "tracked_symbol")) {
            jdbc.update("DELETE FROM " + table);
        }
        YAHOO_CALLS.clear();
    }

    private static String rule(boolean active) {
        return """
                {"name":"規則股票","scope":"STOCK","market":"US","code":"ZZZZ","active":%s,
                "eodConditions":[{"indicatorKey":"RSI14","operator":"GT","value":"0"}],"intradayConditions":[],
                "conditionLogic":"AND","maxNotificationsPerDay":1}""".formatted(active);
    }

    private int rows(String code) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM price_history WHERE code = ?", Integer.class, code);
    }

    @Test
    void ruleStockIsBackfilledAndFetchedUntilTheRuleStops() throws Exception {
        String body = mvc.perform(post("/api/smart-order/rules").contentType("application/json").content(rule(true)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long id = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.id")).longValue();

        // 背景補歷史：不在自選股，也補得到，20 日均線與 RSI 有值
        long until = System.currentTimeMillis() + 10_000;
        while (rows("ZZZZ") < 40 && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        assertThat(rows("ZZZZ")).isEqualTo(40);
        mvc.perform(get("/api/price/ZZZZ/history")).andExpect(jsonPath("$[39].ma20").isNumber())
                .andExpect(jsonPath("$[39].rsi14").isNumber());
        // 網頁的自選股清單照舊不含它
        mvc.perform(get("/api/symbols")).andExpect(jsonPath("$.length()").value(0));

        // 每天的美股抓取包含它
        assertThat(targets.codes("US")).containsExactly("ZZZZ");
        YAHOO_CALLS.clear();
        usPrices.ingestUsPriceHistory();
        assertThat(YAHOO_CALLS).containsExactly("ZZZZ");

        // 停用：不再抓，已抓的資料不刪
        mvc.perform(put("/api/smart-order/rules/" + id).contentType("application/json").content(rule(false)))
                .andExpect(status().isOk());
        assertThat(targets.codes("US")).isEmpty();
        YAHOO_CALLS.clear();
        usPrices.ingestUsPriceHistory();
        assertThat(YAHOO_CALLS).isEmpty();
        assertThat(rows("ZZZZ")).isEqualTo(40);

        // 重新啟用再刪除：也不再抓
        mvc.perform(put("/api/smart-order/rules/" + id).contentType("application/json").content(rule(true)))
                .andExpect(status().isOk());
        assertThat(targets.codes("US")).containsExactly("ZZZZ");
        mvc.perform(delete("/api/smart-order/rules/" + id)).andExpect(status().isNoContent());
        assertThat(targets.codes("US")).isEmpty();
        assertThat(rows("ZZZZ")).isEqualTo(40);
    }
}
