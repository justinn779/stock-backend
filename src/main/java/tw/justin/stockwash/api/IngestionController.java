package tw.justin.stockwash.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.ingestion.IngestResult;
import tw.justin.stockwash.ingestion.QuoteIngestionService;

/**
 * 驗證用端點：手動觸發一次抓取 + 洗價，回傳原始報價與清洗後報價。
 * 之後會換成排程自動觸發，這個端點留著方便手動測試。
 */
@RestController
public class IngestionController {

    private final QuoteIngestionService quoteIngestionService;

    public IngestionController(QuoteIngestionService quoteIngestionService) {
        this.quoteIngestionService = quoteIngestionService;
    }

    @GetMapping("/api/ingestion/run")
    public IngestResult run() {
        return quoteIngestionService.ingestAll();
    }
}
