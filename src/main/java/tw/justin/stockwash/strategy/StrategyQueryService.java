package tw.justin.stockwash.strategy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.ScreenerDtos;
import tw.justin.stockwash.screener.ScreenerQueryService;
import tw.justin.stockwash.screener.ScreenerTexts;
import tw.justin.stockwash.strategy.BacktestCalendar.Period;
import tw.justin.stockwash.strategy.TuningRunStore.Subject;

/** 組合策略 API 的回應。 */
@Service
public class StrategyQueryService {

    private final StrategyStore strategies;
    private final TuningRunStore runs;
    private final ScreenerQueryService performance;

    public StrategyQueryService(StrategyStore strategies, TuningRunStore runs, ScreenerQueryService performance) {
        this.strategies = strategies;
        this.runs = runs;
        this.performance = performance;
    }

    public StrategyDtos.Overview overview() {
        Map<String, List<StrategyDtos.Activation>> activations = new HashMap<>();
        String next = null; // 由新到舊，後一筆的啟用時間就是前一筆的結束時間
        List<StrategyStore.Activation> history = strategies.activations();
        for (StrategyStore.Activation a : history) {
            String activatedAt = ScreenerDtos.timestamp(a.activatedAt());
            activations.computeIfAbsent(a.version(), key -> new ArrayList<>())
                    .add(new StrategyDtos.Activation(activatedAt, next, a.source().name(), a.previousVersion()));
            next = activatedAt;
        }
        Map<String, ScreenerDtos.Stats> live = performance.summaryByVersion();
        List<StrategyDtos.Version> versions = strategies.versions().stream()
                .map(v -> new StrategyDtos.Version(v.version(), v.basedOn(), v.changeSummary(),
                        StrategyDtos.Params.from(v.params()), activations.getOrDefault(v.version(), List.of()),
                        backtest(v.version()),
                        live.getOrDefault(v.version(), ScreenerQueryService.emptySummary())))
                .toList();
        return new StrategyDtos.Overview(history.get(0).version(), strategies.autoUpdateEnabled(), versions,
                ScreenerTexts.DISCLAIMER);
    }

    private StrategyDtos.Backtest backtest(String version) {
        return runs.latestBacktestOf(version).map(run -> {
            Map<Period, BacktestStats> stats = runs.backtests(run.id(),
                    version.equals(run.adoptedVersion()) ? Subject.CANDIDATE : Subject.CURRENT);
            return new StrategyDtos.Backtest(run.id(), run.dataDate(),
                    StrategyDtos.Stats.from(stats.get(Period.FULL)),
                    StrategyDtos.Stats.from(stats.get(Period.VALIDATION)),
                    StrategyTexts.notes(run.settings().costPct()));
        }).orElse(null);
    }

    public List<StrategyDtos.Run> runs(int limit) {
        return runs.latest(limit).stream().map(this::toResponse).toList();
    }

    public Optional<StrategyDtos.Run> run(long id) {
        return runs.find(id).map(this::toResponse);
    }

    public StrategyDtos.Run toResponse(TuningRunStore.Run run) {
        Map<Period, BacktestStats> current = runs.backtests(run.id(), Subject.CURRENT);
        Map<Period, BacktestStats> candidate = runs.backtests(run.id(), Subject.CANDIDATE);
        StrategyStore.Version base = strategies.version(run.baseVersion()).orElseThrow();
        return new StrategyDtos.Run(run.id(), run.dataDate(), run.status().name(), run.step(),
                run.decision() == null ? null : run.decision().name(), run.adoptedVersion(), run.candidatesTested(),
                current.isEmpty() ? null : evaluation(base.version(), base.params(), base.changeSummary(), current),
                run.candidate() == null ? null
                        : evaluation(null, run.candidate(), run.candidateChange(), candidate),
                runs.checks(run.id()).stream().map(StrategyDtos.Check::from).toList(),
                StrategyDtos.Settings.from(run.settings()), StrategyTexts.notes(run.settings().costPct()),
                run.message(), ScreenerDtos.timestamp(run.startedAt()), ScreenerDtos.timestamp(run.finishedAt()));
    }

    private static StrategyDtos.Evaluation evaluation(String version, StrategyParams params, String change,
            Map<Period, BacktestStats> stats) {
        return new StrategyDtos.Evaluation(version, StrategyDtos.Params.from(params), change,
                StrategyDtos.Stats.from(stats.get(Period.TUNING)),
                StrategyDtos.Stats.from(stats.get(Period.VALIDATION)),
                StrategyDtos.Stats.from(stats.get(Period.FULL)));
    }

    /** 空的代表這次執行沒有明細：還沒完成，或已經被更新的執行取代。 */
    public Optional<StrategyDtos.TradePage> trades(long runId, TuningRunStore.TradeFilter filter, int page,
            int size) {
        if (runs.countTrades(runId, new TuningRunStore.TradeFilter(null, null)) == 0) {
            return Optional.empty();
        }
        long total = runs.countTrades(runId, filter);
        return Optional.of(new StrategyDtos.TradePage(
                runs.trades(runId, filter, page, size).stream().map(StrategyDtos.TradeItem::from).toList(), page, size,
                total, (total + size - 1) / size));
    }
}
