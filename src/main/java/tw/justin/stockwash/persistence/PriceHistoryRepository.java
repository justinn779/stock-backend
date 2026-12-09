package tw.justin.stockwash.persistence;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface PriceHistoryRepository extends JpaRepository<PriceHistory, Long> {

    List<PriceHistory> findTop180ByCodeOrderByTradeDateDesc(String code);

    @Transactional
    void deleteByCodeAndTradeDate(String code, LocalDate tradeDate);
}
