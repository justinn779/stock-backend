package tw.justin.stockwash.scoring;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ScoringController {

    private final ScoringService scoringService;

    public ScoringController(ScoringService scoringService) {
        this.scoringService = scoringService;
    }

    @GetMapping("/api/scoring/{code}")
    public StandardScoreDto score(@PathVariable String code, @RequestParam String market) {
        return scoringService.score(code, market);
    }
}
