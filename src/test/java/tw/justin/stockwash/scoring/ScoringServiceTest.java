package tw.justin.stockwash.scoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.ChipMetricRepository;
import tw.justin.stockwash.persistence.FundamentalMetric;
import tw.justin.stockwash.persistence.FundamentalMetricRepository;
import tw.justin.stockwash.persistence.MacroIndicator;
import tw.justin.stockwash.persistence.MacroIndicatorRepository;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.persistence.PriceHistoryRepository;
import tw.justin.stockwash.persistence.UsChipMetric;
import tw.justin.stockwash.persistence.UsChipMetricRepository;
import tw.justin.stockwash.persistence.UsFundamentalMetric;
import tw.justin.stockwash.persistence.UsFundamentalMetricRepository;
import tw.justin.stockwash.persistence.UsMacroIndicator;
import tw.justin.stockwash.persistence.UsMacroIndicatorRepository;

/**
 * ScoringService 的核心計分邏輯驗證。
 *
 * 大部分測試案例的分數都是手算好的固定值：技術面用一段嚴格遞增的 20 天收盤價序列
 * （RSI 必定超買=-1、MACD 柱狀圖必定翻正=+1、價格必站上均線=+1，且不受雙精度誤差影響），
 * 其餘構面則直接用整數訊號（+1/-1/0）湊出可手算的加權結果，藉此在不重算指標演算法的前提下，
 * 驗證「不同輸入組合 -> 分數與建議（BUY/HOLD/SELL）」的對應關係是否符合預期。
 */
@ExtendWith(MockitoExtension.class)
class ScoringServiceTest {

    @Mock
    private PriceHistoryRepository priceHistoryRepository;
    @Mock
    private ChipMetricRepository chipMetricRepository;
    @Mock
    private UsChipMetricRepository usChipMetricRepository;
    @Mock
    private FundamentalMetricRepository fundamentalMetricRepository;
    @Mock
    private UsFundamentalMetricRepository usFundamentalMetricRepository;
    @Mock
    private MacroIndicatorRepository macroIndicatorRepository;
    @Mock
    private UsMacroIndicatorRepository usMacroIndicatorRepository;

    private ScoringService newService() {
        return new ScoringService(priceHistoryRepository, chipMetricRepository, usChipMetricRepository,
                fundamentalMetricRepository, usFundamentalMetricRepository, macroIndicatorRepository,
                usMacroIndicatorRepository);
    }

    private HorizonScore horizon(StandardScoreDto dto, String name) {
        return dto.horizons().stream().filter(h -> h.horizon().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("找不到 horizon " + name));
    }

    private DimensionScore dimension(HorizonScore horizon, String name) {
        return horizon.dimensions().stream().filter(d -> d.dimension().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("找不到 dimension " + name));
    }

    /** 20 天嚴格遞增收盤價（100..119），回傳順序符合 repository 契約（最新在前）。 */
    private List<PriceHistory> risingPriceSeries() {
        List<PriceHistory> ascending = new ArrayList<>();
        LocalDate date = LocalDate.of(2024, 1, 1);
        for (int i = 0; i < 20; i++) {
            BigDecimal close = BigDecimal.valueOf(100 + i);
            ascending.add(new PriceHistory("2330", date.plusDays(i), close, close, close, close, 1_000L,
                    Instant.parse("2024-01-01T00:00:00Z")));
        }
        List<PriceHistory> newestFirst = new ArrayList<>(ascending);
        Collections.reverse(newestFirst);
        return newestFirst;
    }

    private List<ChipMetric> chipRowsAllSameSign(long institutionalNetShares, long marginBalanceChange, int count) {
        List<ChipMetric> rows = new ArrayList<>();
        LocalDate date = LocalDate.of(2024, 2, 10);
        for (int i = 0; i < count; i++) {
            rows.add(new ChipMetric("2330", date.minusDays(i), null, null, null, institutionalNetShares, null,
                    marginBalanceChange, null, null, Instant.parse("2024-02-10T00:00:00Z")));
        }
        return rows;
    }

    @Test
    void score_twMarketBullishInputs_returnsHandCalculatedScoresAndActions() {
        when(priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc("2330")).thenReturn(risingPriceSeries());
        when(chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc("2330"))
                .thenReturn(chipRowsAllSameSign(1_000L, -100L, 5));
        when(fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc("2330")).thenReturn(List.of(
                new FundamentalMetric("2330", LocalDate.of(2024, 3, 1), BigDecimal.valueOf(10), BigDecimal.valueOf(6),
                        null, "2024-02", null, null, BigDecimal.valueOf(20), Instant.parse("2024-03-01T00:00:00Z"))));
        when(macroIndicatorRepository.findTop24ByOrderByYearMonthDesc()).thenReturn(List.of(
                new MacroIndicator("2024-02", null, null, null, 38, "黃紅", Instant.parse("2024-02-01T00:00:00Z")),
                new MacroIndicator("2024-01", null, null, null, 30, "黃紅", Instant.parse("2024-01-01T00:00:00Z"))));

        StandardScoreDto result = newService().score("2330", "TW");

        assertThat(result.code()).isEqualTo("2330");
        assertThat(result.market()).isEqualTo("TW");

        HorizonScore shortHorizon = horizon(result, "SHORT");
        assertThat(dimension(shortHorizon, "TECHNICAL").score()).isEqualByComparingTo(new BigDecimal("0.3333"));
        assertThat(dimension(shortHorizon, "CHIP").score()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(dimension(shortHorizon, "MACRO").score()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(shortHorizon.score()).isEqualByComparingTo(new BigDecimal("0.6167"));
        assertThat(shortHorizon.action()).isEqualTo("BUY");
        assertThat(shortHorizon.weights().get("TECHNICAL")).isEqualByComparingTo(new BigDecimal("0.5"));
        assertThat(shortHorizon.weights().get("CHIP")).isEqualByComparingTo(new BigDecimal("0.3"));

        HorizonScore midHorizon = horizon(result, "MID");
        assertThat(dimension(midHorizon, "TECHNICAL").score()).isEqualByComparingTo(new BigDecimal("0.6667"));
        assertThat(midHorizon.score()).isEqualByComparingTo(new BigDecimal("0.7000"));
        assertThat(midHorizon.action()).isEqualTo("BUY");

        HorizonScore longHorizon = horizon(result, "LONG");
        assertThat(dimension(longHorizon, "TECHNICAL").score()).isEqualByComparingTo(new BigDecimal("-1"));
        assertThat(longHorizon.score()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(longHorizon.action()).isEqualTo("HOLD");
    }

    @Test
    void score_twMarketBearishInputs_returnsSellForShortAndMidHorizons() {
        when(priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc("2317")).thenReturn(List.of());
        when(chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc("2317"))
                .thenReturn(chipRowsAllSameSign(-1_000L, 100L, 5));
        when(fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc("2317")).thenReturn(List.of(
                new FundamentalMetric("2317", LocalDate.of(2024, 3, 1), BigDecimal.valueOf(30), BigDecimal.ZERO, null,
                        "2024-02", null, null, BigDecimal.valueOf(-20), Instant.parse("2024-03-01T00:00:00Z"))));
        when(macroIndicatorRepository.findTop24ByOrderByYearMonthDesc()).thenReturn(List.of(
                new MacroIndicator("2024-02", null, null, null, 16, "藍", Instant.parse("2024-02-01T00:00:00Z")),
                new MacroIndicator("2024-01", null, null, null, 24, "黃藍", Instant.parse("2024-01-01T00:00:00Z"))));

        StandardScoreDto result = newService().score("2317", "TW");

        HorizonScore shortHorizon = horizon(result, "SHORT");
        assertThat(dimension(shortHorizon, "TECHNICAL").score()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(shortHorizon.score()).isEqualByComparingTo(new BigDecimal("-0.4500"));
        assertThat(shortHorizon.action()).isEqualTo("SELL");

        HorizonScore midHorizon = horizon(result, "MID");
        assertThat(midHorizon.score()).isEqualByComparingTo(new BigDecimal("-0.5000"));
        assertThat(midHorizon.action()).isEqualTo("SELL");

        HorizonScore longHorizon = horizon(result, "LONG");
        assertThat(longHorizon.score()).isEqualByComparingTo(new BigDecimal("-0.1500"));
        assertThat(longHorizon.action()).isEqualTo("HOLD");
    }

    @Test
    void score_whenAllRepositoriesEmpty_returnsNaDimensionsAndHoldForEveryHorizon() {
        when(priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc("0000")).thenReturn(List.of());
        when(chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc("0000")).thenReturn(List.of());
        when(fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc("0000")).thenReturn(List.of());
        when(macroIndicatorRepository.findTop24ByOrderByYearMonthDesc()).thenReturn(List.of());

        StandardScoreDto result = newService().score("0000", "TW");

        for (HorizonScore h : result.horizons()) {
            assertThat(h.score()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(h.action()).isEqualTo("HOLD");
            assertThat(dimension(h, "TECHNICAL").rationale()).contains("尚無");
            assertThat(dimension(h, "CHIP").rationale()).contains("尚無");
            assertThat(dimension(h, "FUNDAMENTAL").rationale()).contains("尚無");
            assertThat(dimension(h, "MACRO").rationale()).contains("尚無");
        }
    }

    @Test
    void score_whenOnlyOnePriceBarAvailable_technicalShortTurnsBearishWhileMidAndLongAreInsufficient() {
        BigDecimal close = BigDecimal.valueOf(100);
        when(priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc("1101")).thenReturn(List.of(
                new PriceHistory("1101", LocalDate.of(2024, 5, 1), close, close, close, close, 500L,
                        Instant.parse("2024-05-01T00:00:00Z"))));
        when(chipMetricRepository.findTop30ByCodeOrderByTradeDateDesc("1101")).thenReturn(List.of());
        when(fundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc("1101")).thenReturn(List.of());
        when(macroIndicatorRepository.findTop24ByOrderByYearMonthDesc()).thenReturn(List.of());

        StandardScoreDto result = newService().score("1101", "TW");

        HorizonScore shortHorizon = horizon(result, "SHORT");
        DimensionScore shortTechnical = dimension(shortHorizon, "TECHNICAL");
        assertThat(shortTechnical.score()).isEqualByComparingTo(new BigDecimal("-1"));
        assertThat(shortTechnical.rationale()).contains("MACD");
        assertThat(shortHorizon.score()).isEqualByComparingTo(new BigDecimal("-0.5000"));
        assertThat(shortHorizon.action()).isEqualTo("SELL");

        HorizonScore midHorizon = horizon(result, "MID");
        assertThat(dimension(midHorizon, "TECHNICAL").rationale()).isEqualTo("資料不足");
        assertThat(midHorizon.score()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(midHorizon.action()).isEqualTo("HOLD");

        HorizonScore longHorizon = horizon(result, "LONG");
        assertThat(dimension(longHorizon, "TECHNICAL").rationale()).isEqualTo("資料不足");
        assertThat(longHorizon.action()).isEqualTo("HOLD");
    }

    @Test
    void score_usMarket_delegatesToUsRepositoriesAndWeightsThemCorrectly() {
        when(priceHistoryRepository.findTop180ByCodeOrderByTradeDateDesc("AAPL")).thenReturn(List.of());
        when(usChipMetricRepository.findTop30ByCodeOrderByAsOfDateDesc("AAPL")).thenReturn(List.of(
                new UsChipMetric("AAPL", LocalDate.of(2024, 4, 1), 90, null, null, 500L, null, null,
                        Instant.parse("2024-04-01T00:00:00Z"))));
        when(usFundamentalMetricRepository.findTop30ByCodeOrderByAsOfDateDesc("AAPL")).thenReturn(List.of(
                new UsFundamentalMetric("AAPL", LocalDate.of(2024, 4, 1), BigDecimal.valueOf(5), null, "2024Q1", null,
                        null, BigDecimal.valueOf(-10), Instant.parse("2024-04-01T00:00:00Z"))));
        when(usMacroIndicatorRepository.findTop24ByOrderByYearMonthDesc()).thenReturn(List.of(
                new UsMacroIndicator("2024-03", BigDecimal.valueOf(0.5), BigDecimal.valueOf(105),
                        BigDecimal.valueOf(4.0), Instant.parse("2024-04-01T00:00:00Z")),
                new UsMacroIndicator("2024-02", BigDecimal.valueOf(0.4), BigDecimal.valueOf(100),
                        BigDecimal.valueOf(4.5), Instant.parse("2024-03-01T00:00:00Z"))));

        StandardScoreDto result = newService().score("AAPL", "US");

        assertThat(result.market()).isEqualTo("US");

        HorizonScore shortHorizon = horizon(result, "SHORT");
        assertThat(dimension(shortHorizon, "CHIP").score()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(shortHorizon.score()).isEqualByComparingTo(new BigDecimal("0.4500"));
        assertThat(shortHorizon.action()).isEqualTo("BUY");

        HorizonScore midHorizon = horizon(result, "MID");
        assertThat(dimension(midHorizon, "FUNDAMENTAL").score()).isEqualByComparingTo(new BigDecimal("-0.5"));
        assertThat(midHorizon.score()).isEqualByComparingTo(new BigDecimal("0.3500"));
        assertThat(midHorizon.action()).isEqualTo("BUY");

        HorizonScore longHorizon = horizon(result, "LONG");
        assertThat(dimension(longHorizon, "FUNDAMENTAL").score()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(longHorizon.score()).isEqualByComparingTo(new BigDecimal("0.7625"));
        assertThat(longHorizon.action()).isEqualTo("BUY");
    }
}
