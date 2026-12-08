package tw.justin.stockwash.api;

import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.config.IngestionProperties;
import tw.justin.stockwash.persistence.Recommendation;
import tw.justin.stockwash.signal.SignalEngineService;

/**
 * 驗證用端點：手動觸發一次三層訊號計算與彙總，回傳每個標的的最終建議。
 */
@RestController
public class SignalController {

    private final SignalEngineService signalEngineService;
    private final IngestionProperties ingestionProperties;

    public SignalController(SignalEngineService signalEngineService, IngestionProperties ingestionProperties) {
        this.signalEngineService = signalEngineService;
        this.ingestionProperties = ingestionProperties;
    }

    @GetMapping("/api/signals/run")
    public List<Recommendation> run() {
        List<String> symbols = new ArrayList<>(ingestionProperties.getTwSymbolCodes());
        symbols.addAll(ingestionProperties.getUsSymbolCodes());
        return signalEngineService.runAll(symbols);
    }
}
