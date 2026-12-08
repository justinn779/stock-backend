package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RawQuoteRepository extends JpaRepository<RawQuote, Long> {

    List<RawQuote> findTop50BySymbolOrderByFetchedAtDesc(String symbol);
}
