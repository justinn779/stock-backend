package tw.justin.stockwash.config;

import java.util.List;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "stockwash.ingestion")
public class IngestionProperties {

    public record SymbolEntry(String code, String nameZh, String nameEn) {
    }

    private List<SymbolEntry> twSymbols = List.of();
    private List<SymbolEntry> usSymbols = List.of();

    public List<SymbolEntry> getTwSymbols() {
        return twSymbols;
    }

    public void setTwSymbols(List<SymbolEntry> twSymbols) {
        this.twSymbols = twSymbols;
    }

    public List<SymbolEntry> getUsSymbols() {
        return usSymbols;
    }

    public void setUsSymbols(List<SymbolEntry> usSymbols) {
        this.usSymbols = usSymbols;
    }

    public List<String> getTwSymbolCodes() {
        return twSymbols.stream().map(SymbolEntry::code).toList();
    }

    public List<String> getUsSymbolCodes() {
        return usSymbols.stream().map(SymbolEntry::code).toList();
    }

    public SymbolEntry findEntry(String code) {
        return Stream.concat(twSymbols.stream(), usSymbols.stream())
                .filter(e -> e.code().equalsIgnoreCase(code))
                .findFirst()
                .orElse(null);
    }
}
