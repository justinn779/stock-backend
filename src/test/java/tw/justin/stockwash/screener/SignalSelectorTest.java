package tw.justin.stockwash.screener;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.scoring.StrategyParams;

/** 驗收條件 A3：門檻、最多 5 檔、不硬湊、排除條件、同分排序。 */
class SignalSelectorTest {

    private static SignalSelector.Candidate stock(String code, String shortScore, String midScore, String ratio) {
        return new SignalSelector.Candidate(code, code, Exchange.TWSE, BigDecimal.TEN, new BigDecimal(shortScore),
                new BigDecimal(midScore), new BigDecimal(ratio), List.of(), BigDecimal.ONE);
    }

    private static List<String> codes(Direction direction, List<SignalSelector.Candidate> candidates) {
        return SignalSelector.select(direction, candidates, StrategyParams.V1.entryThreshold()).stream().map(SignalSelector.Candidate::code).toList();
    }

    @Test
    void thresholdIsExclusiveAndListIsNotPadded() {
        List<SignalSelector.Candidate> all = List.of(stock("1001", "0.3001", "0", "0"),
                stock("1002", "0.3000", "0", "0"), stock("1003", "0", "0", "0"), stock("1004", "-0.3000", "0", "0"),
                stock("1005", "-0.3001", "0", "0"));
        assertThat(codes(Direction.LONG, all)).containsExactly("1001");
        assertThat(codes(Direction.SHORT, all)).containsExactly("1005");
        assertThat(codes(Direction.LONG, List.of())).isEmpty();
    }

    @Test
    void ordersByShortMidRatioThenCodeRegardlessOfInputOrder() {
        List<SignalSelector.Candidate> longs = new ArrayList<>(List.of(stock("1007", "0.5", "0.1", "0.1"),
                stock("1001", "0.5", "0.1", "0.1"), stock("1003", "0.5", "0.1", "0.2"),
                stock("1004", "0.5", "0.2", "-0.9"), stock("1005", "0.6", "-0.5", "0"),
                stock("1006", "0.4", "0.9", "0.9")));
        List<SignalSelector.Candidate> shorts = new ArrayList<>(List.of(stock("2007", "-0.5", "-0.1", "-0.1"),
                stock("2001", "-0.5", "-0.1", "-0.1"), stock("2003", "-0.5", "-0.1", "-0.2"),
                stock("2004", "-0.5", "-0.2", "0.9"), stock("2005", "-0.6", "0.5", "0"),
                stock("2006", "-0.4", "-0.9", "-0.9")));
        for (int seed = 0; seed < 10; seed++) {
            Collections.shuffle(longs, new Random(seed));
            Collections.shuffle(shorts, new Random(seed));
            assertThat(codes(Direction.LONG, longs)).containsExactly("1005", "1004", "1003", "1001", "1007");
            assertThat(codes(Direction.SHORT, shorts)).containsExactly("2005", "2004", "2003", "2001", "2007");
        }
    }

    @ParameterizedTest
    @CsvSource({ "60,1000000000,true", "59,1000000000,false", "60,999999999,false" })
    void eligibility(int historyDays, long turnover20Days, boolean expected) {
        assertThat(EligibilityService.isEligible(new ScreenerStore.Liquidity("1001", "x", Exchange.TPEX, historyDays,
                turnover20Days, BigDecimal.TEN, 1))).isEqualTo(expected);
    }
}
