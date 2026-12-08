package tw.justin.stockwash.persistence;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface TrackedSymbolRepository extends JpaRepository<TrackedSymbol, Long> {

    List<TrackedSymbol> findByMarketOrderByCodeAsc(String market);

    Optional<TrackedSymbol> findByMarketAndCode(String market, String code);

    boolean existsByMarketAndCode(String market, String code);

    @Transactional
    void deleteByMarketAndCode(String market, String code);
}
