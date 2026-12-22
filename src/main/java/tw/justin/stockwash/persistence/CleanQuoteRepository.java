package tw.justin.stockwash.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CleanQuoteRepository extends JpaRepository<CleanQuote, Long> {

    List<CleanQuote> findTop50BySymbolAndSourceIsNotNullOrderByTsDesc(String symbol);
}
