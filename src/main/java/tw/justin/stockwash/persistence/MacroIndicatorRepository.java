package tw.justin.stockwash.persistence;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MacroIndicatorRepository extends JpaRepository<MacroIndicator, Long> {

    List<MacroIndicator> findTop24ByOrderByYearMonthDesc();

    Optional<MacroIndicator> findByYearMonth(String yearMonth);
}
