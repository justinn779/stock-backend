package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SmartOrderTriggerLogRepository extends JpaRepository<SmartOrderTriggerLog, Long> {

    List<SmartOrderTriggerLog> findTop50ByOrderByTriggeredAtDesc();

    List<SmartOrderTriggerLog> findTop50ByRuleIdOrderByTriggeredAtDesc(Long ruleId);
}
