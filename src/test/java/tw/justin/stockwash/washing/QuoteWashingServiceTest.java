package tw.justin.stockwash.washing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tw.justin.stockwash.ingestion.RawQuoteDto;
import tw.justin.stockwash.persistence.CleanQuote;
import tw.justin.stockwash.persistence.CleanQuoteRepository;

/**
 * 洗價引擎（多來源報價交叉比對、信心分數計算、異常值過濾）核心邏輯驗證。
 * cleanQuoteRepository.saveAll 直接回傳傳入的清單，讓測試能專注在洗價計算本身。
 */
@ExtendWith(MockitoExtension.class)
class QuoteWashingServiceTest {

    @Mock
    private CleanQuoteRepository cleanQuoteRepository;

    private QuoteWashingService newService() {
        return new QuoteWashingService(cleanQuoteRepository);
    }

    @SuppressWarnings("unchecked")
    private void stubSaveAllToReturnInput() {
        when(cleanQuoteRepository.saveAll(anyList()))
                .thenAnswer(invocation -> List.copyOf((List<CleanQuote>) invocation.getArgument(0)));
    }

    private RawQuoteDto quote(String symbol, String source, double price, Instant sourceTimestamp) {
        return new RawQuoteDto(symbol, "TW", source, BigDecimal.valueOf(price), null, null, null, sourceTimestamp);
    }

    @Test
    void wash_twoSourcesWithConsistentPrices_returnsMedianPriceAndFullConfidence() {
        stubSaveAllToReturnInput();
        Instant now = Instant.now();
        List<RawQuoteDto> raw = List.of(
                quote("2330", "sourceA", 600.0, now),
                quote("2330", "sourceB", 600.0, now));

        List<CleanQuote> result = newService().wash(raw);

        assertThat(result).hasSize(1);
        CleanQuote clean = result.get(0);
        assertThat(clean.getSymbol()).isEqualTo("2330");
        assertThat(clean.getPrice()).isEqualByComparingTo(BigDecimal.valueOf(600));
        assertThat(clean.getSourceCount()).isEqualTo(2);
        assertThat(clean.getMaxDeviationPct()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(clean.getConfidence()).isEqualByComparingTo(new BigDecimal("1.0000"));
    }

    @Test
    void wash_twoSourcesWithDivergentPrices_computesMedianAndLowersConfidence() {
        stubSaveAllToReturnInput();
        Instant now = Instant.now();
        List<RawQuoteDto> raw = List.of(
                quote("2330", "sourceA", 595.0, now),
                quote("2330", "sourceB", 605.0, now));

        List<CleanQuote> result = newService().wash(raw);

        assertThat(result).hasSize(1);
        CleanQuote clean = result.get(0);
        assertThat(clean.getPrice()).isEqualByComparingTo(BigDecimal.valueOf(600));
        assertThat(clean.getMaxDeviationPct()).isEqualByComparingTo(new BigDecimal("1.666700"));
        assertThat(clean.getConfidence()).isEqualByComparingTo(new BigDecimal("0.8333"));
    }

    @Test
    void wash_singleSource_capsConfidenceAtPoint6EvenWithoutPriceDeviation() {
        stubSaveAllToReturnInput();
        Instant now = Instant.now();
        List<RawQuoteDto> raw = List.of(quote("2330", "sourceA", 600.0, now));

        List<CleanQuote> result = newService().wash(raw);

        assertThat(result).hasSize(1);
        CleanQuote clean = result.get(0);
        assertThat(clean.getSourceCount()).isEqualTo(1);
        assertThat(clean.getConfidence()).isEqualByComparingTo(new BigDecimal("0.6000"));
    }

    @Test
    void wash_whenAllQuotesAreStale_fallsBackToUsingAllOfThemInstead() {
        stubSaveAllToReturnInput();
        Instant staleTimestamp = Instant.now().minusSeconds(13 * 60);
        List<RawQuoteDto> raw = List.of(
                quote("2330", "sourceA", 600.0, staleTimestamp),
                quote("2330", "sourceB", 602.0, staleTimestamp));

        List<CleanQuote> result = newService().wash(raw);

        assertThat(result).hasSize(1);
        CleanQuote clean = result.get(0);
        assertThat(clean.getSourceCount()).isEqualTo(2);
        assertThat(clean.getPrice()).isEqualByComparingTo(BigDecimal.valueOf(601));
    }

    @Test
    void wash_quotesWithNullPrice_areFilteredOutAndProduceNoCleanQuote() {
        stubSaveAllToReturnInput();
        Instant now = Instant.now();
        RawQuoteDto nullPriceQuote = new RawQuoteDto("2330", "TW", "sourceA", null, null, null, null, now);
        List<RawQuoteDto> raw = List.of(nullPriceQuote);

        List<CleanQuote> result = newService().wash(raw);

        assertThat(result).isEmpty();
    }

    @Test
    void wash_multipleSymbols_washesEachSymbolIndependently() {
        stubSaveAllToReturnInput();
        Instant now = Instant.now();
        List<RawQuoteDto> raw = List.of(
                quote("2330", "sourceA", 600.0, now),
                quote("2330", "sourceB", 600.0, now),
                quote("0050", "sourceA", 150.0, now));

        List<CleanQuote> result = newService().wash(raw);

        assertThat(result).hasSize(2);
        assertThat(result).extracting(CleanQuote::getSymbol).containsExactlyInAnyOrder("2330", "0050");
        CleanQuote etf = result.stream().filter(c -> c.getSymbol().equals("0050")).findFirst().orElseThrow();
        assertThat(etf.getSourceCount()).isEqualTo(1);
        assertThat(etf.getPrice()).isEqualByComparingTo(BigDecimal.valueOf(150));
    }
}
