package tw.justin.stockwash.persistence;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface MarketChipSummaryRepository extends JpaRepository<MarketChipSummary, Long> {

    List<MarketChipSummary> findTop30ByMarketOrderByTradeDateDesc(String market);

    Optional<MarketChipSummary> findByMarketAndTradeDate(String market, LocalDate tradeDate);

    @Transactional
    void deleteByMarketAndTradeDate(String market, LocalDate tradeDate);
}
