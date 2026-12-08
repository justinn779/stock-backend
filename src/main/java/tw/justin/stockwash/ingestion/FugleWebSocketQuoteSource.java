package tw.justin.stockwash.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tw.justin.stockwash.config.FugleProperties;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 台股第二來源：富果行情 WebSocket（免費方案 5 個訂閱名額）。
 * 訂閱 trades 頻道，推送進來的成交資訊快取在記憶體，QuoteIngestionService 來 fetch 時直接讀快取。
 * 連線規格來自官方文件：auth -> authenticated -> subscribe，伺服器每 30 秒會做 WebSocket Ping，
 * 斷線會自動重連並重新訂閱。
 */
@Component
public class FugleWebSocketQuoteSource implements QuoteSource {

    private static final Logger log = LoggerFactory.getLogger(FugleWebSocketQuoteSource.class);
    private static final URI ENDPOINT = URI.create("wss://api.fugle.tw/marketdata/v1.0/stock/streaming");
    private static final int RECONNECT_DELAY_SECONDS = 5;

    private final FugleProperties properties;
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, RawQuoteDto> latestQuotes = new ConcurrentHashMap<>();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    private volatile WebSocket webSocket;

    public FugleWebSocketQuoteSource(FugleProperties properties, TrackedSymbolRepository trackedSymbolRepository) {
        this.properties = properties;
        this.trackedSymbolRepository = trackedSymbolRepository;
    }

    @PostConstruct
    void start() {
        if (properties.getApiKey().isBlank()) {
            log.warn("尚未設定 FUGLE_API_KEY，略過富果 WebSocket 連線");
            return;
        }
        connect();
    }

    @PreDestroy
    void stop() {
        WebSocket ws = webSocket;
        if (ws != null) {
            ws.abort();
        }
    }

    private void connect() {
        httpClient.newWebSocketBuilder()
                .buildAsync(ENDPOINT, new FugleListener())
                .thenAccept(ws -> {
                    this.webSocket = ws;
                    log.info("富果 WebSocket 連線已建立");
                })
                .exceptionally(ex -> {
                    log.error("富果 WebSocket 連線失敗：{}", ex.getMessage());
                    scheduleReconnect();
                    return null;
                });
    }

    private void scheduleReconnect() {
        CompletableFuture.delayedExecutor(RECONNECT_DELAY_SECONDS, TimeUnit.SECONDS).execute(this::connect);
    }

    private void sendAuth(WebSocket ws) {
        ObjectNode auth = objectMapper.createObjectNode();
        auth.put("event", "auth");
        auth.putObject("data").put("apikey", properties.getApiKey());
        ws.sendText(auth.toString(), true);
    }

    private void subscribeConfiguredSymbols(WebSocket ws) {
        List<String> symbols = trackedSymbolRepository.findByMarketOrderByCodeAsc("TW")
                .stream().map(TrackedSymbol::getCode).toList();
        if (symbols.isEmpty()) {
            return;
        }
        ObjectNode msg = objectMapper.createObjectNode();
        msg.put("event", "subscribe");
        ObjectNode data = msg.putObject("data");
        data.put("channel", "trades");
        ArrayNode arr = data.putArray("symbols");
        symbols.forEach(arr::add);
        ws.sendText(msg.toString(), true);
        log.info("富果 WebSocket 訂閱 trades 頻道：{}", symbols);
    }

    @Override
    public String sourceName() {
        return "FUGLE_WS";
    }

    @Override
    public List<RawQuoteDto> fetch(List<String> symbols) {
        List<RawQuoteDto> result = new ArrayList<>();
        for (String symbol : symbols) {
            RawQuoteDto dto = latestQuotes.get(symbol);
            if (dto != null) {
                result.add(dto);
            }
        }
        return result;
    }

    private void handleMessage(String message) {
        JsonNode root;
        try {
            root = objectMapper.readTree(message);
        } catch (Exception e) {
            log.warn("解析富果訊息失敗：{}", e.getMessage());
            return;
        }
        String event = root.path("event").asText("");
        switch (event) {
            case "authenticated" -> {
                WebSocket ws = webSocket;
                if (ws != null) {
                    subscribeConfiguredSymbols(ws);
                }
            }
            case "data", "snapshot" -> handleData(root);
            case "error" -> log.warn("富果 WebSocket 回報錯誤：{}", root.path("data").toString());
            default -> {
                // heartbeat、subscribed、pong 等先不處理
            }
        }
    }

    private void handleData(JsonNode root) {
        if (!"trades".equals(root.path("channel").asText(""))) {
            return;
        }
        JsonNode data = root.path("data");
        String symbol = data.hasNonNull("symbol") ? data.get("symbol").asText() : null;
        if (symbol == null) {
            return;
        }
        BigDecimal price = decimalOrNull(data, "price");
        BigDecimal bid = decimalOrNull(data, "bid");
        BigDecimal ask = decimalOrNull(data, "ask");
        Long volume = data.hasNonNull("volume") ? data.get("volume").asLong() : null;
        // 文件：時間欄位是微秒，換算成毫秒
        Instant ts = data.hasNonNull("time")
                ? Instant.ofEpochMilli(data.get("time").asLong() / 1000)
                : Instant.now();
        latestQuotes.put(symbol, new RawQuoteDto(symbol, "TW", sourceName(), price, bid, ask, volume, ts));
    }

    private BigDecimal decimalOrNull(JsonNode node, String field) {
        if (!node.hasNonNull(field)) {
            return null;
        }
        try {
            return new BigDecimal(node.get(field).asText());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private class FugleListener implements WebSocket.Listener {

        private final StringBuilder messageBuffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket ws) {
            log.info("富果 WebSocket 已開啟，送出驗證訊息");
            sendAuth(ws);
            WebSocket.Listener.super.onOpen(ws);
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            messageBuffer.append(data);
            ws.request(1);
            if (last) {
                String message = messageBuffer.toString();
                messageBuffer.setLength(0);
                handleMessage(message);
            }
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            log.error("富果 WebSocket 發生錯誤：{}", error.getMessage());
            scheduleReconnect();
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            log.warn("富果 WebSocket 連線關閉 code={} reason={}", statusCode, reason);
            scheduleReconnect();
            return null;
        }
    }
}
