package tw.justin.stockwash.marketindex;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.IndexPriceHistory;
import tw.justin.stockwash.persistence.IndexPriceHistoryRepository;

/**
 * 大盤指數（目前只有台股加權指數 TAIEX）查詢與手動觸發端點。
 */
@RestController
public class IndexPriceController {

    private static final String TAIEX_CODE = "TAIEX";

    private final IndexPriceIngestionService indexPriceIngestionService;
    private final IndexPriceHistoryRepository indexPriceHistoryRepository;

    public IndexPriceController(IndexPriceIngestionService indexPriceIngestionService,
            IndexPriceHistoryRepository indexPriceHistoryRepository) {
        this.indexPriceIngestionService = indexPriceIngestionService;
        this.indexPriceHistoryRepository = indexPriceHistoryRepository;
    }

    @GetMapping("/api/index/taiex/run")
    public List<IndexPriceHistoryDto> run() {
        return indexPriceIngestionService.ingestTaiexHistory().stream().map(IndexPriceHistoryDto::from).toList();
    }

    @GetMapping("/api/index/taiex/history")
    public List<IndexPriceHistoryDto> history() {
        List<IndexPriceHistory> history = new ArrayList<>(
                indexPriceHistoryRepository.findTop300ByIndexCodeOrderByTradeDateDesc(TAIEX_CODE));
        Collections.reverse(history);
        return history.stream().map(IndexPriceHistoryDto::from).toList();
    }
}
