package tw.justin.stockwash.fundamental;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.FundamentalMetricRepository;

/**
 * 台股基本面（本益比/殖利率/淨值比、月營收）查詢與手動觸發端點。
 */
@RestController
public class FundamentalController {

    private final FundamentalIngestionService fundamentalIngestionService;
    private final FundamentalMetricRepository fundamentalMetricRepository;

    public FundamentalController(FundamentalIngestionService fundamentalIngestionService,
            FundamentalMetricRepository fundamentalMetricRepository) {
        this.fundamentalIngestionService = fundamentalIngestionService;
        this.fundamentalMetricRepository = fundamentalMetricRepository;
    }

    @GetMapping("/api/fundamental/run")
    public List<FundamentalMetricDto> run() {
        return fundamentalIngestionService.ingestTwFundamentals();
    }

    @GetMapping("/api/fundamental/{code}/history")
    public List<FundamentalMetricDto> history(@PathVariable String code) {
        List<FundamentalMetric> history = new ArrayList<>(
                fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code));
        Collections.reverse(history);
        return history.stream().map(FundamentalMetricDto::from).toList();
    }
}
