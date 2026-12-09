package tw.justin.stockwash.smartorder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.persistence.TelegramPollState;
import tw.justin.stockwash.persistence.TelegramPollStateRepository;
import tw.justin.stockwash.persistence.TelegramSubscription;
import tw.justin.stockwash.persistence.TelegramSubscriptionRepository;

/**
 * 用 Telegram Bot API 推播通知，以及用輪詢 getUpdates（而非 webhook）取得使用者對 Bot 發送 /start 後的 chat_id。
 * 選輪詢是因為 Render 免費層會冷啟動，webhook 在冷啟動期間可能漏接；輪詢每分鐘查一次比較穩，
 * 代價是綁定不是即時的，最多延遲到下一次輪詢。
 */
@Service
public class TelegramNotifierService {

    private static final Logger log = LoggerFactory.getLogger(TelegramNotifierService.class);
    private static final String API_BASE = "https://api.telegram.org/bot";

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final TelegramSubscriptionRepository telegramSubscriptionRepository;
    private final TelegramPollStateRepository telegramPollStateRepository;

    @Value("${stockwash.telegram.bot-token:}")
    private String botToken;

    public TelegramNotifierService(TelegramSubscriptionRepository telegramSubscriptionRepository,
            TelegramPollStateRepository telegramPollStateRepository) {
        this.telegramSubscriptionRepository = telegramSubscriptionRepository;
        this.telegramPollStateRepository = telegramPollStateRepository;
        this.restClient = ExternalHttpClients.timeoutBuilder().build();
    }

    public boolean isConfigured() {
        return botToken != null && !botToken.isBlank();
    }

    /** 送給所有已綁定且 active 的訂閱者，只要有任何一個成功就回傳 true。 */
    public boolean notifyAll(String text) {
        if (!isConfigured()) {
            log.warn("智慧單通知：尚未設定 TELEGRAM_BOT_TOKEN，略過發送");
            return false;
        }
        List<TelegramSubscription> subscriptions = telegramSubscriptionRepository.findByActiveTrue();
        if (subscriptions.isEmpty()) {
            log.warn("智慧單通知：尚未綁定任何 Telegram chat_id，略過發送");
            return false;
        }
        boolean anySent = false;
        for (TelegramSubscription sub : subscriptions) {
            if (sendMessage(sub.getChatId(), text)) {
                anySent = true;
            }
        }
        return anySent;
    }

    private boolean sendMessage(String chatId, String text) {
        try {
            restClient.post()
                    .uri(API_BASE + botToken + "/sendMessage")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(java.util.Map.of("chat_id", chatId, "text", text))
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (Exception e) {
            log.error("Telegram 推播失敗（chat_id={}）：{}", chatId, e.getMessage());
            return false;
        }
    }

    /** 每分鐘輪詢一次，找有沒有人對 Bot 發送新訊息（通常是 /start），抓 chat_id 存起來。 */
    @Scheduled(fixedRate = 60000)
    public void pollForNewSubscribers() {
        if (!isConfigured()) {
            return;
        }
        try {
            TelegramPollState state = telegramPollStateRepository.findById(1L).orElse(null);
            long offset = state == null ? 0 : state.getLastUpdateId() + 1;
            String body = restClient.get()
                    .uri(API_BASE + botToken + "/getUpdates?offset={offset}&timeout=0", offset)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            if (!root.path("ok").asBoolean(false)) {
                return;
            }
            long maxUpdateId = offset - 1;
            for (JsonNode update : root.path("result")) {
                long updateId = update.path("update_id").asLong();
                maxUpdateId = Math.max(maxUpdateId, updateId);
                JsonNode message = update.path("message");
                String chatId = message.path("chat").path("id").asText(null);
                if (chatId == null) {
                    continue;
                }
                linkChatId(chatId);
            }
            if (state == null) {
                state = new TelegramPollState(1L, maxUpdateId, Instant.now());
            } else {
                state.setLastUpdateId(maxUpdateId);
                state.setUpdatedAt(Instant.now());
            }
            telegramPollStateRepository.save(state);
        } catch (Exception e) {
            log.error("Telegram 輪詢 getUpdates 失敗：{}", e.getMessage());
        }
    }

    private void linkChatId(String chatId) {
        boolean alreadyLinked = telegramSubscriptionRepository.findByActiveTrue().stream()
                .anyMatch(s -> s.getChatId().equals(chatId));
        if (alreadyLinked) {
            return;
        }
        telegramSubscriptionRepository.save(new TelegramSubscription(chatId, Instant.now(), true));
        log.info("智慧單：新綁定 Telegram chat_id={}", chatId);
        sendMessage(chatId, "已綁定成功，之後智慧單條件成立時會從這裡通知你。");
    }
}
