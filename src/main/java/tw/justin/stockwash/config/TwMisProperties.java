package tw.justin.stockwash.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "stockwash.tw-mis")
public class TwMisProperties {

    private String baseUrl = "https://mis.twse.com.tw/stock/api/getStockInfo.jsp";

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }
}
