package tw.justin.stockwash.washing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.ingestion.RawQuoteDto;
import tw.justin.stockwash.persistence.CleanQuote;
import tw.justin.stockwash.persistence.CleanQuoteRepository;

/**
 * 洗價引擎：把同一標的在不同來源的原始報價，整理成單一「清洗後報價」。
 * 做法：
 * 1. 過濾掉太舊（超過 STALE_THRESHOLD）的報價，但如果全部都舊，退回全部使用（總比沒有好）。
 * 2. 用中位數當共識價格，避免單一來源異常值直接影響結果。
 * 3. 算出來源間最大價差百分比，價差愈大、來源愈少，信心分數愈低。
 */
@Service
public class QuoteWashingService {

    private static final Duration STALE_THRESHOLD = Duration.ofMinutes(10);

    private final CleanQuoteRepository cleanQuoteRepository;

    public QuoteWashingService(CleanQuoteRepository cleanQuoteRepository) {
        this.cleanQuoteRepository = cleanQuoteRepository;
    }

    public List<CleanQuote> wash(List<RawQuoteDto> rawQuotes) {
        Instant now = Instant.now();
        Map<String, List<RawQuoteDto>> bySymbol = rawQuotes.stream()
                .filter(q -> q.price() != null)
                .collect(Collectors.groupingBy(RawQuoteDto::symbol));

        List<CleanQuote> results = new ArrayList<>();
        for (Map.Entry<String, List<RawQuoteDto>> entry : bySymbol.entrySet()) {
            CleanQuote clean = washOne(entry.getKey(), entry.getValue(), now);
            if (clean != null) {
                results.add(clean);
            }
        }
        return cleanQuoteRepository.saveAll(results);
    }

    private CleanQuote washOne(String symbol, List<RawQuoteDto> quotes, Instant now) {
        List<RawQuoteDto> fresh = quotes.stream()
                .filter(q -> q.sourceTimestamp() != null
                        && Duration.between(q.sourceTimestamp(), now).compareTo(STALE_THRESHOLD) <= 0)
                .toList();
        List<RawQuoteDto> usable = fresh.isEmpty() ? quotes : fresh;
        if (usable.isEmpty()) {
            return null;
        }

        List<BigDecimal> prices = usable.stream()
                .map(RawQuoteDto::price)
                .sorted()
                .toList();
        BigDecimal median = median(prices);
        BigDecimal min = prices.get(0);
        BigDecimal max = prices.get(prices.size() - 1);
        BigDecimal maxDeviationPct = median.signum() == 0
                ? BigDecimal.ZERO
                : max.subtract(min).divide(median, 6, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100));

        BigDecimal confidence = computeConfidence(usable.size(), maxDeviationPct);
        String market = usable.get(0).market();

        return new CleanQuote(symbol, market, median, confidence, usable.size(), maxDeviationPct, now);
    }

    private BigDecimal median(List<BigDecimal> sortedPrices) {
        int n = sortedPrices.size();
        if (n % 2 == 1) {
            return sortedPrices.get(n / 2);
        }
        return sortedPrices.get(n / 2 - 1).add(sortedPrices.get(n / 2))
                .divide(BigDecimal.valueOf(2));
    }

    private BigDecimal computeConfidence(int sourceCount, BigDecimal maxDeviationPct) {
        BigDecimal base = BigDecimal.ONE.subtract(
                maxDeviationPct.divide(BigDecimal.TEN, 6, RoundingMode.HALF_UP));
        if (sourceCount < 2) {
            base = base.min(BigDecimal.valueOf(0.6));
        }
        if (base.compareTo(BigDecimal.valueOf(0.1)) < 0) {
            base = BigDecimal.valueOf(0.1);
        }
        if (base.compareTo(BigDecimal.ONE) > 0) {
            base = BigDecimal.ONE;
        }
        return base.setScale(4, RoundingMode.HALF_UP);
    }
}
