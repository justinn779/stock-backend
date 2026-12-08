package tw.justin.stockwash.chip;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.ChipMetricRepository;

/**
 * 台股籌碼面（三大法人買賣超、融資融券餘額）查詢與手動觸發端點。
 */
@RestController
public class ChipController {

    private final ChipIngestionService chipIngestionService;
    private final ChipMetricRepository chipMetricRepository;

    public ChipController(ChipIngestionService chipIngestionService, ChipMetricRepository chipMetricRepository) {
        this.chipIngestionService = chipIngestionService;
        this.chipMetricRepository = chipMetricRepository;
    }

    @GetMapping("/api/chip/run")
    public List<ChipMetricDto> run() {
        return chipIngestionService.ingestTwChipData();
    }

    @GetMapping("/api/chip/{code}/history")
    public List<ChipMetricDto> history(@PathVariable String code) {
        List<ChipMetric> history = new ArrayList<>(chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc(code));
        Collections.reverse(history);
        return history.stream().map(ChipMetricDto::from).toList();
    }
}
