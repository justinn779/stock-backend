package tw.justin.stockwash.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SignalEntityRepository extends JpaRepository<SignalEntity, Long> {
}
