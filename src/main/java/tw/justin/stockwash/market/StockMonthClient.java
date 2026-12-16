package tw.justin.stockwash.market;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 證交所 STOCK_DAY：單一上市股票一整個月的日成交，用來替歷史不足的自選股補資料。 */
@Component
public class StockMonthClient {

    private final MarketHttpClient http;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public StockMonthClient(MarketHttpClient http) {
        this.http = http;
    }

    /** 沒有資料（上市前，或不是上市股票）時回傳空的 map。 */
    public Map<LocalDate, MarketRows.Price> month(String code, YearMonth month) {
        byte[] body = http.twse(MarketSource.TWSE_PRICE, "/exchangeReport/STOCK_DAY?response=json&date="
                + month.toString().replace("-", "") + "01&stockNo=" + code);
        Map<LocalDate, MarketRows.Price> rows = new LinkedHashMap<>();
        try {
            JsonNode root = objectMapper.readTree(body);
            if (!"OK".equals(root.path("stat").asText())) {
                return rows;
            }
            for (JsonNode row : root.path("data")) {
                MarketRows.Price price = new MarketRows.Price(code, null,
                        MarketDataClient.decimal(row.path(3).asText()), MarketDataClient.decimal(row.path(4).asText()),
                        MarketDataClient.decimal(row.path(5).asText()), MarketDataClient.decimal(row.path(6).asText()),
                        MarketDataClient.integer(row.path(1).asText()), MarketDataClient.integer(row.path(2).asText()));
                if (price.close() != null) {
                    rows.put(rocDate(row.path(0).asText()), price);
                }
            }
            return rows;
        } catch (IOException | RuntimeException e) {
            throw new SourceException(MarketSource.TWSE_PRICE, SourceException.Kind.FAILED,
                    code + " " + month + " 的日成交無法解析");
        }
    }

    /** 民國日期，例如 115/12/08。 */
    private static LocalDate rocDate(String text) {
        String[] parts = text.strip().split("/");
        return LocalDate.of(Integer.parseInt(parts[0]) + 1911, Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
    }
}
