package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UsMacroIndicatorRepository extends JpaRepository<UsMacroIndicator, Long> {

    List<UsMacroIndicator> findTop24ByOrderByYearMonthDesc();
}
