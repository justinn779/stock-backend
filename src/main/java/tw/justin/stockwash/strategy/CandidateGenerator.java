package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tw.justin.stockwash.scoring.StrategyParams;

/** 從目前版本產生候選：每次只改一個參數、往下或往上一步。順序固定，同分時前面的優先。 */
final class CandidateGenerator {

    static final String THRESHOLD_LABEL = "入選最低分數";
    private static final int MAX_WEIGHT = 4;
    private static final BigDecimal TECHNICAL_STEP = new BigDecimal("0.1");
    private static final BigDecimal TECHNICAL_MIN = new BigDecimal("0.2");
    private static final BigDecimal TECHNICAL_MAX = new BigDecimal("0.7");
    private static final BigDecimal THRESHOLD_STEP = new BigDecimal("0.05");
    private static final BigDecimal THRESHOLD_MIN = new BigDecimal("0.25");
    private static final BigDecimal THRESHOLD_MAX = new BigDecimal("0.45");

    record Candidate(StrategyParams params, String changeSummary) {
    }

    private CandidateGenerator() {
    }

    /** @param existing 所有既有版本。換算後和它們相同的候選會去掉，剛退回的版本才不會下週又換上 */
    static List<Candidate> generate(StrategyParams base, Collection<StrategyParams> existing) {
        Set<StrategyParams> seen = new HashSet<>();
        existing.forEach(params -> seen.add(normalize(params)));
        seen.add(normalize(base));
        List<Candidate> result = new ArrayList<>();
        for (Candidate candidate : neighbours(base)) {
            if (isAllowed(candidate.params()) && seen.add(normalize(candidate.params()))) {
                result.add(candidate);
            }
        }
        return result;
    }

    private static List<Candidate> neighbours(StrategyParams p) {
        List<Candidate> result = new ArrayList<>();
        for (int step : new int[] { -1, 1 }) {
            int weight = p.rsiWeight() + step;
            result.add(new Candidate(new StrategyParams(weight, p.macdWeight(), p.ma5Weight(), p.technicalWeight(),
                    p.entryThreshold()), "RSI 權重 " + p.rsiWeight() + " → " + weight));
        }
        for (int step : new int[] { -1, 1 }) {
            int weight = p.macdWeight() + step;
            result.add(new Candidate(new StrategyParams(p.rsiWeight(), weight, p.ma5Weight(), p.technicalWeight(),
                    p.entryThreshold()), "MACD 權重 " + p.macdWeight() + " → " + weight));
        }
        for (int step : new int[] { -1, 1 }) {
            int weight = p.ma5Weight() + step;
            result.add(new Candidate(new StrategyParams(p.rsiWeight(), p.macdWeight(), weight, p.technicalWeight(),
                    p.entryThreshold()), "MA5 權重 " + p.ma5Weight() + " → " + weight));
        }
        for (BigDecimal step : new BigDecimal[] { TECHNICAL_STEP.negate(), TECHNICAL_STEP }) {
            StrategyParams changed = new StrategyParams(p.rsiWeight(), p.macdWeight(), p.ma5Weight(),
                    p.technicalWeight().add(step), p.entryThreshold());
            result.add(new Candidate(changed, "技術面權重 " + text(p.technicalWeight()) + " → "
                    + text(changed.technicalWeight()) + "（籌碼面 " + text(p.chipWeight()) + " → "
                    + text(changed.chipWeight()) + "）"));
        }
        for (BigDecimal step : new BigDecimal[] { THRESHOLD_STEP.negate(), THRESHOLD_STEP }) {
            StrategyParams changed = new StrategyParams(p.rsiWeight(), p.macdWeight(), p.ma5Weight(),
                    p.technicalWeight(), p.entryThreshold().add(step));
            result.add(new Candidate(changed,
                    THRESHOLD_LABEL + " " + text(p.entryThreshold()) + " → " + text(changed.entryThreshold())));
        }
        return result;
    }

    private static boolean isAllowed(StrategyParams p) {
        return allowedWeight(p.rsiWeight()) && allowedWeight(p.macdWeight()) && allowedWeight(p.ma5Weight())
                && p.rsiWeight() + p.macdWeight() + p.ma5Weight() > 0
                && between(p.technicalWeight(), TECHNICAL_MIN, TECHNICAL_MAX)
                && between(p.entryThreshold(), THRESHOLD_MIN, THRESHOLD_MAX);
    }

    private static boolean allowedWeight(int weight) {
        return weight >= 0 && weight <= MAX_WEIGHT;
    }

    private static boolean between(BigDecimal value, BigDecimal min, BigDecimal max) {
        return value.compareTo(min) >= 0 && value.compareTo(max) <= 0;
    }

    /** 三個相對權重約分，例如 2、2、2 和 1、1、1 的結果相同。 */
    private static StrategyParams normalize(StrategyParams p) {
        int divisor = BigInteger.valueOf(p.rsiWeight()).gcd(BigInteger.valueOf(p.macdWeight()))
                .gcd(BigInteger.valueOf(p.ma5Weight())).intValue();
        return new StrategyParams(p.rsiWeight() / divisor, p.macdWeight() / divisor, p.ma5Weight() / divisor,
                p.technicalWeight(), p.entryThreshold());
    }

    private static String text(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
