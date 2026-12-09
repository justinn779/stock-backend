package tw.justin.stockwash.price;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PriceController {

    private final PriceIngestionService priceIngestionService;
    private final UsPriceIngestionService usPriceIngestionService;

    public PriceController(PriceIngestionService priceIngestionService, UsPriceIngestionService usPriceIngestionService) {
        this.priceIngestionService = priceIngestionService;
        this.usPriceIngestionService = usPriceIngestionService;
    }

    @GetMapping("/api/price/run")
    public List<PriceHistoryDto> run() {
        return priceIngestionService.ingestTwPriceHistory();
    }

    @GetMapping("/api/price/us/run")
    public List<PriceHistoryDto> runUs() {
        return usPriceIngestionService.ingestUsPriceHistory();
    }

    @GetMapping("/api/price/{code}/history")
    public List<PriceHistoryDto> history(@PathVariable String code) {
        return priceIngestionService.history(code);
    }
}
