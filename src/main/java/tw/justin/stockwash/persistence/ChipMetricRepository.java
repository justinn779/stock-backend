package tw.justin.stockwash.persistence;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface ChipMetricRepository extends JpaRepository<ChipMetric, Long> {

    List<ChipMetric> findTop30ByCodeOrderByTradeDateDesc(String code);

    @Transactional
    void deleteByCodeAndTradeDate(String code, LocalDate tradeDate);
}
