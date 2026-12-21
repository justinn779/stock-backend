package tw.justin.stockwash.strategy;

import java.util.List;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.strategy.BacktestCalendar.Period;

/**
 * 調整的判斷：在調整期從候選中選出一個，再用驗證期決定要不要換。不使用亂數，相同資料一定得到相同結果。
 * 只有一個候選會進入驗證期，失敗也不改試第二名，否則等於用驗證期挑選。
 */
final class Tuner {

    /** validation、full 只有目前版本和進入驗證的候選才有，沒有時是 null。trades 涵蓋有回測的期間。 */
    record Evaluation(StrategyParams params, String changeSummary, BacktestStats tuning, BacktestStats validation,
            BacktestStats full, List<Trade> trades) {
    }

    /**
     * @param best   調整期平均報酬最高的候選，沒有候選達到最低筆數時是 null
     * @param checks 沒有進入驗證時是空的
     */
    record Outcome(int candidatesTested, Evaluation current, Evaluation best, List<AdoptionRule.Check> checks) {

        boolean passed() {
            return !checks.isEmpty() && checks.stream().allMatch(AdoptionRule.Check::passed);
        }
    }

    private record Tested(CandidateGenerator.Candidate candidate, Backtester.Result tuning) {
    }

    private Tuner() {
    }

    /** @param beforeEach 每次回測之前呼叫，丟出例外就會停止 */
    static Outcome tune(BacktestData data, StrategyParams base, List<CandidateGenerator.Candidate> candidates,
            TuningSettings settings, Runnable beforeEach) {
        beforeEach.run();
        BacktestStats tuning = Backtester.run(data, base, Period.TUNING).stats();
        Backtester.Result full = Backtester.run(data, base, Period.FULL);
        Evaluation current = new Evaluation(base, null, tuning,
                Backtester.run(data, base, Period.VALIDATION).stats(), full.stats(), full.trades());

        Tested best = null;
        for (CandidateGenerator.Candidate candidate : candidates) {
            beforeEach.run();
            Backtester.Result result = Backtester.run(data, candidate.params(), Period.TUNING);
            if (result.stats().trades() >= settings.minTuningTrades() && result.stats().trades() > 0
                    && (best == null || AdoptionRule.greater(result.stats().avgNetReturnPct(),
                            best.tuning().stats().avgNetReturnPct()))) {
                best = new Tested(candidate, result);
            }
        }
        if (best == null) {
            return new Outcome(candidates.size(), current, null, List.of());
        }
        StrategyParams params = best.candidate().params();
        BacktestStats bestTuning = best.tuning().stats();
        boolean better = tuning.avgNetReturnPct() == null
                || AdoptionRule.greater(bestTuning.avgNetReturnPct(), tuning.avgNetReturnPct());
        if (!better) {
            return new Outcome(candidates.size(), current, new Evaluation(params, best.candidate().changeSummary(),
                    bestTuning, null, null, best.tuning().trades()), List.of());
        }
        beforeEach.run();
        BacktestStats validation = Backtester.run(data, params, Period.VALIDATION).stats();
        Backtester.Result bestFull = Backtester.run(data, params, Period.FULL);
        return new Outcome(candidates.size(), current,
                new Evaluation(params, best.candidate().changeSummary(), bestTuning, validation, bestFull.stats(),
                        bestFull.trades()),
                AdoptionRule.check(validation, current.validation(), settings.minValidationTrades()));
    }
}
