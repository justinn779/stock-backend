package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TelegramSubscriptionRepository extends JpaRepository<TelegramSubscription, Long> {

    List<TelegramSubscription> findByActiveTrue();
}
