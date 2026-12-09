package tw.justin.stockwash.usfundamental;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.UsFundamentalMetric;
import tw.justin.stockwash.persistence.UsFundamentalMetricRepository;

@RestController
public class UsFundamentalController {

    private final UsFundamentalIngestionService usFundamentalIngestionService;
    private final UsFundamentalMetricRepository usFundamentalMetricRepository;

    public UsFundamentalController(UsFundamentalIngestionService usFundamentalIngestionService,
            UsFundamentalMetricRepository usFundamentalMetricRepository) {
        this.usFundamentalIngestionService = usFundamentalIngestionService;
        this.usFundamentalMetricRepository = usFundamentalMetricRepository;
    }

    @GetMapping("/api/us-fundamental/run")
    public List<UsFundamentalMetricDto> run() {
        return usFundamentalIngestionService.ingestUsFundamentals();
    }

    @GetMapping("/api/us-fundamental/{code}/history")
    public List<UsFundamentalMetricDto> history(@PathVariable String code) {
        List<UsFundamentalMetric> history = new ArrayList<>(
                usFundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc(code));
        Collections.reverse(history);
        return history.stream().map(UsFundamentalMetricDto::from).toList();
    }
}
