package tw.justin.stockwash.persistence;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface IndexPriceHistoryRepository extends JpaRepository<IndexPriceHistory, Long> {

    List<IndexPriceHistory> findTop300ByIndexCodeOrderByTradeDateDesc(String indexCode);

    @Transactional
    void deleteByIndexCodeAndTradeDate(String indexCode, LocalDate tradeDate);
}
