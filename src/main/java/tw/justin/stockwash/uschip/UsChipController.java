package tw.justin.stockwash.uschip;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.UsChipMetric;
import tw.justin.stockwash.persistence.UsChipMetricRepository;

@RestController
public class UsChipController {

    private final UsChipIngestionService usChipIngestionService;
    private final UsChipMetricRepository usChipMetricRepository;

    public UsChipController(UsChipIngestionService usChipIngestionService,
            UsChipMetricRepository usChipMetricRepository) {
        this.usChipIngestionService = usChipIngestionService;
        this.usChipMetricRepository = usChipMetricRepository;
    }

    @GetMapping("/api/us-chip/run")
    public List<UsChipMetricDto> run() {
        return usChipIngestionService.ingestUsChip();
    }

    @GetMapping("/api/us-chip/{code}/history")
    public List<UsChipMetricDto> history(@PathVariable String code) {
        List<UsChipMetric> history = new ArrayList<>(usChipMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code));
        Collections.reverse(history);
        return history.stream().map(UsChipMetricDto::from).toList();
    }
}
