package tw.justin.stockwash.api;

import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.Recommendation;
import tw.justin.stockwash.persistence.RecommendationRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 給前端儀表板用的投資建議查詢端點。
 */
@RestController
public class RecommendationController {

    private final RecommendationRepository recommendationRepository;
    private final TrackedSymbolRepository trackedSymbolRepository;

    public RecommendationController(RecommendationRepository recommendationRepository,
            TrackedSymbolRepository trackedSymbolRepository) {
        this.recommendationRepository = recommendationRepository;
        this.trackedSymbolRepository = trackedSymbolRepository;
    }

    @GetMapping("/api/recommendations")
    public List<Recommendation> latest() {
        List<String> symbols = new ArrayList<>(trackedSymbolRepository.findByMarketOrderByCodeAsc("TW")
                .stream().map(TrackedSymbol::getCode).toList());
        symbols.addAll(trackedSymbolRepository.findByMarketOrderByCodeAsc("US")
                .stream().map(TrackedSymbol::getCode).toList());
        List<Recommendation> result = new ArrayList<>();
        for (String symbol : symbols) {
            List<Recommendation> history = recommendationRepository.findTop1BySymbolOrderByTsDesc(symbol);
            if (!history.isEmpty()) {
                result.add(history.get(0));
            }
        }
        return result;
    }

    @GetMapping("/api/recommendations/{symbol}")
    public ResponseEntity<Recommendation> one(@PathVariable String symbol) {
        List<Recommendation> history = recommendationRepository.findTop1BySymbolOrderByTsDesc(symbol);
        return history.isEmpty() ? ResponseEntity.notFound().build() : ResponseEntity.ok(history.get(0));
    }
}
