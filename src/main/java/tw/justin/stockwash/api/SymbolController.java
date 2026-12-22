package tw.justin.stockwash.api;

import tw.justin.stockwash.quote.QuoteService;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 前端維護追蹤清單用的端點：新增/刪除/查詢要追蹤的台美股標的。
 */
@RestController
@RequestMapping("/api/symbols")
public class SymbolController {

    private static final Set<String> VALID_MARKETS = Set.of("TW", "US");

    private final TrackedSymbolRepository repository;
    private final QuoteService quotes;

    public SymbolController(TrackedSymbolRepository repository, QuoteService quotes) {
        this.repository = repository;
        this.quotes = quotes;
    }

    @GetMapping
    public List<TrackedSymbolDto> list(@RequestParam(required = false) String market) {
        List<TrackedSymbol> symbols = market == null
                ? repository.findAll()
                : repository.findByMarketOrderByCodeAsc(market.toUpperCase());
        return symbols.stream().map(TrackedSymbolDto::from).toList();
    }

    public record AddSymbolRequest(String code, String market, String nameZh, String nameEn) {
    }

    @PostMapping
    public ResponseEntity<TrackedSymbolDto> add(@RequestBody AddSymbolRequest request) {
        String code = request.code() == null ? "" : request.code().trim().toUpperCase();
        String market = request.market() == null ? "" : request.market().trim().toUpperCase();
        if (code.isEmpty() || !VALID_MARKETS.contains(market)) {
            return ResponseEntity.badRequest().build();
        }
        if (repository.existsByMarketAndCode(market, code)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        TrackedSymbol saved = repository
                .save(new TrackedSymbol(code, market, blankToNull(request.nameZh()), blankToNull(request.nameEn()),
                        Instant.now()));
        quotes.refreshNew(market, code); // 背景抓，不等它
        return ResponseEntity.ok(TrackedSymbolDto.from(saved));
    }

    @DeleteMapping("/{market}/{code}")
    public ResponseEntity<Void> remove(@PathVariable String market, @PathVariable String code) {
        repository.deleteByMarketAndCode(market.toUpperCase(), code.toUpperCase());
        return ResponseEntity.noContent().build();
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
