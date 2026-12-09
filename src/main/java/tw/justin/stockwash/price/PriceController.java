package tw.justin.stockwash.price;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PriceController {

    private final PriceIngestionService priceIngestionService;

    public PriceController(PriceIngestionService priceIngestionService) {
        this.priceIngestionService = priceIngestionService;
    }

    @GetMapping("/api/price/run")
    public List<PriceHistoryDto> run() {
        return priceIngestionService.ingestTwPriceHistory();
    }

    @GetMapping("/api/price/{code}/history")
    public List<PriceHistoryDto> history(@PathVariable String code) {
        return priceIngestionService.history(code);
    }
}
