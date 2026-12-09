package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SmartOrderRuleRepository extends JpaRepository<SmartOrderRule, Long> {

    List<SmartOrderRule> findByActiveTrue();
}
