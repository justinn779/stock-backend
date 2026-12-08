package tw.justin.stockwash.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "stockwash.ingestion")
public class IngestionProperties {

    private List<String> twSymbols = List.of();
    private List<String> usSymbols = List.of();

    public List<String> getTwSymbols() {
        return twSymbols;
    }

    public void setTwSymbols(List<String> twSymbols) {
        this.twSymbols = twSymbols;
    }

    public List<String> getUsSymbols() {
        return usSymbols;
    }

    public void setUsSymbols(List<String> usSymbols) {
        this.usSymbols = usSymbols;
    }
}
