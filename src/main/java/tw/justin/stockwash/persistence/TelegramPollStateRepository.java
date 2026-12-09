package tw.justin.stockwash.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface TelegramPollStateRepository extends JpaRepository<TelegramPollState, Long> {
}
