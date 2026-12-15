package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChipMetricRepository extends JpaRepository<ChipMetric, Long> {

    List<ChipMetric> findTop30ByCodeOrderByTradeDateDesc(String code);
}
