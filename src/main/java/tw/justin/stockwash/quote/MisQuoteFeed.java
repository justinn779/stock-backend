package tw.justin.stockwash.quote;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.config.ExternalHttpClients;
import tw.justin.stockwash.config.TwMisProperties;

/**
 * 證交所網站自用的 MIS 端點，沒有官方文件，有速率限制（約 5 秒 3 次）。台股的檢查與備援來源。
 *
 * <p>{@code z} 只有剛撮合時才有值，{@code trade} 才是最近一筆成交。{@code y} 在除權息日是交易所的基準價，
 * 不是前一日收盤價。{@code tlong} 是資料更新時間，不是成交時間。
 */
@Component
public class MisQuoteFeed implements QuoteFeed {

    private static final int BATCH_SIZE = 50;

    private final TwMisProperties properties;
    private final RestClient http = ExternalHttpClients.quoteBuilder().build();

    public MisQuoteFeed(TwMisProperties properties) {
        this.properties = properties;
    }

    @Override
    public QuoteOrigin origin() {
        return QuoteOrigin.TWSE_MIS;
    }

    @Override
    public Map<String, SourceQuote> fetch(List<String> codes, Deadline deadline) {
        Map<String, SourceQuote> result = new HashMap<>();
        for (int from = 0; from < codes.size() && deadline.allowsRequest(); from += BATCH_SIZE) {
            // 不知道是上市還是上櫃，兩個都查；查不到的那一筆 c 是空字串
            String channels = codes.subList(from, Math.min(from + BATCH_SIZE, codes.size())).stream()
                    .map(code -> "tse_" + code + ".tw|otc_" + code + ".tw").collect(Collectors.joining("|"));
            String body = http.get()
                    .uri(properties.getBaseUrl() + "?ex_ch={channels}&json=1&delay=0&_={ts}", channels,
                            System.currentTimeMillis())
                    .retrieve().body(String.class);
            JsonNode rows = Json.parse(body).path("msgArray");
            if (!rows.isArray()) {
                throw new IllegalStateException("回應沒有 msgArray");
            }
            for (JsonNode row : rows) {
                String code = row.path("c").asText("");
                if (!code.isEmpty()) {
                    result.put(code, toQuote(code, row));
                }
            }
        }
        return result;
    }

    private static SourceQuote toQuote(String code, JsonNode row) {
        LocalDate date = date(row.path("d").asText(""));
        BigDecimal volume = Json.decimal(row.path("v"));
        if (volume == null || volume.signum() == 0) {
            // 今天還沒有成交。trade 只有時間沒有日期，不能確定是不是今天的
            return new SourceQuote(code, QuoteOrigin.TWSE_MIS, null, null, Json.decimal(row.path("y")), date);
        }
        JsonNode trade = row.path("trade");
        BigDecimal price = trade.isObject() ? Json.decimal(trade.path("z")) : Json.decimal(row.path("z"));
        Instant time = time(date, (trade.isObject() ? trade : row).path("t").asText(""));
        return new SourceQuote(code, QuoteOrigin.TWSE_MIS, price, time, Json.decimal(row.path("y")), date);
    }

    private static LocalDate date(String text) {
        try {
            return LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static Instant time(LocalDate date, String text) {
        try {
            return date == null ? null : date.atTime(LocalTime.parse(text)).atZone(ClockConfig.TAIPEI).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }
}
