package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RecommendationRepository extends JpaRepository<Recommendation, Long> {

    List<Recommendation> findTop1BySymbolOrderByTsDesc(String symbol);
}
