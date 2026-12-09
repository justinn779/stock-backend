package tw.justin.stockwash.persistence;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface UsFundamentalMetricRepository extends JpaRepository<UsFundamentalMetric, Long> {

    List<UsFundamentalMetric> findTop30ByCodeOrderByAsOfDateDesc(String code);

    @Transactional
    void deleteByCodeAndAsOfDate(String code, LocalDate asOfDate);
}
