package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FundamentalMetricRepository extends JpaRepository<FundamentalMetric, Long> {

    List<FundamentalMetric> findTop30ByCodeOrderByAsOfDateDesc(String code);
}
