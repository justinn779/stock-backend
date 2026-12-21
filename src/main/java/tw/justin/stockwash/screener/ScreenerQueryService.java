package tw.justin.stockwash.screener;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 組合查詢 API 的回應。 */
@Service
public class ScreenerQueryService {

    private static final int MAX_DAILY_ROWS = 250;

    private final ScreenerStore store;
    private final ScreenerRunStore runStore;

    private record GroupKey(LocalDate dataDate, Direction direction) {
    }

    public ScreenerQueryService(ScreenerStore store, ScreenerRunStore runStore) {
        this.store = store;
        this.runStore = runStore;
    }

    /** 指定日期但當天沒有清單時回傳空的 Optional；沒指定日期時一定有回應，從未完成過就是空清單。 */
    public Optional<ScreenerDtos.SignalList> signals(LocalDate date) {
        Optional<ScreenerStore.Day> found = date == null ? store.latestDay() : store.day(date);
        if (found.isEmpty() && date != null) {
            return Optional.empty();
        }
        ScreenerDtos.LastRun lastRun = runStore.latest().map(run -> new ScreenerDtos.LastRun(run.status().name(),
                run.dataDate(), ScreenerDtos.timestamp(run.finishedAt()))).orElse(null);
        if (found.isEmpty()) {
            return Optional.of(new ScreenerDtos.SignalList(null, null, null, 0, Map.of("TWSE", 0, "TPEX", 0), 0,
                    List.of(), List.of(), lastRun, ScreenerTexts.DISCLAIMER));
        }
        ScreenerStore.Day day = found.get();
        Map<Direction, List<ScreenerDtos.Signal>> signals = store.predictions(day.dataDate()).stream()
                .map(ScreenerDtos.Signal::from).collect(Collectors.groupingBy(ScreenerDtos.Signal::direction));
        return Optional.of(new ScreenerDtos.SignalList(day.dataDate(), ScreenerDtos.timestamp(day.completedAt()),
                day.strategyVersion(), day.scannedTwse() + day.scannedTpex(),
                Map.of("TWSE", day.scannedTwse(), "TPEX", day.scannedTpex()), day.eligibleCount(),
                signals.getOrDefault(Direction.LONG, List.of()), signals.getOrDefault(Direction.SHORT, List.of()),
                lastRun, ScreenerTexts.DISCLAIMER));
    }

    public ScreenerDtos.PredictionPage predictions(Direction direction, String strategyVersion, int page, int size) {
        long total = store.countPredictions(direction, strategyVersion);
        return new ScreenerDtos.PredictionPage(store.predictionPage(direction, strategyVersion, page, size).stream()
                .map(ScreenerDtos.PredictionItem::from).toList(), page, size, total, (total + size - 1) / size);
    }

    /** 某個資料日、某個方向的結果。 */
    private record DayGroup(ScreenerStore.Day day, Direction direction, PerformanceCalculator.Group group) {
    }

    /** 新到舊。 */
    private List<DayGroup> groups(Direction direction, String strategyVersion) {
        Map<GroupKey, List<ScreenerStore.OutcomeRow>> predictions = store.outcomeRows(direction, strategyVersion)
                .stream().collect(Collectors.groupingBy(row -> new GroupKey(row.dataDate(), row.direction())));
        Map<GroupKey, ScreenerStore.Control> controls = store.controls(direction, strategyVersion).stream()
                .collect(Collectors.toMap(c -> new GroupKey(c.dataDate(), c.direction()), c -> c));
        List<DayGroup> groups = new ArrayList<>();
        for (ScreenerStore.Day day : store.allDays()) {
            if (strategyVersion != null && !strategyVersion.equals(day.strategyVersion())) {
                continue;
            }
            for (Direction d : direction == null ? Direction.values() : new Direction[] { direction }) {
                GroupKey key = new GroupKey(day.dataDate(), d);
                groups.add(new DayGroup(day, d, new PerformanceCalculator.Group(
                        predictions.getOrDefault(key, List.of()), controls.get(key))));
            }
        }
        return groups;
    }

    private static ScreenerDtos.Stats summary(List<DayGroup> groups) {
        return PerformanceCalculator.summary(groups.stream().map(DayGroup::group).toList());
    }

    public ScreenerDtos.Performance performance(Direction direction, String strategyVersion) {
        List<DayGroup> groups = groups(direction, strategyVersion);
        List<ScreenerDtos.DailyStats> daily = groups.stream().limit(MAX_DAILY_ROWS)
                .map(g -> new ScreenerDtos.DailyStats(g.day().dataDate(),
                        g.group().control() == null ? null : g.group().control().outcomeDate(), g.direction(),
                        g.day().strategyVersion(), PerformanceCalculator.daily(g.group()))).toList();
        // 先比長度，v10 才會排在 v9 後面
        List<String> versions = store.allDays().stream().map(ScreenerStore.Day::strategyVersion).distinct()
                .sorted(Comparator.comparing(String::length).thenComparing(Comparator.naturalOrder())).toList();
        return new ScreenerDtos.Performance(summary(groups), daily, versions, ScreenerTexts.DISCLAIMER);
    }

    /** 每個策略版本的累計結果，和 performance 指定版本時的 summary 相同。沒有清單的版本不在裡面。 */
    public Map<String, ScreenerDtos.Stats> summaryByVersion() {
        Map<String, ScreenerDtos.Stats> result = new HashMap<>();
        groups(null, null).stream().collect(Collectors.groupingBy(g -> g.day().strategyVersion()))
                .forEach((version, groups) -> result.put(version, summary(groups)));
        return result;
    }

    /** 某個版本在指定時間以後發布的清單的累計結果。 */
    public ScreenerDtos.Stats summarySince(String strategyVersion, Instant since) {
        return summary(groups(null, strategyVersion).stream()
                .filter(g -> !g.day().completedAt().isBefore(since)).toList());
    }

    public static ScreenerDtos.Stats emptySummary() {
        return PerformanceCalculator.summary(List.of());
    }

    public Optional<ScreenerDtos.RunResponse> run(long id) {
        return runStore.find(id).map(this::toResponse);
    }

    public ScreenerDtos.RunResponse toResponse(ScreenerRunStore.Run run) {
        String notification = store.day(run.dataDate()).map(ScreenerStore.Day::notification).orElse("PENDING");
        return new ScreenerDtos.RunResponse(run.id(), run.dataDate(), run.status().name(), run.step(),
                run.failedSource(), switch (notification) {
                    case "SENDING" -> "PENDING";
                    case "UNCERTAIN" -> "FAILED"; // 不確定有沒有送達，不會重送
                    default -> notification;
                }, ScreenerDtos.timestamp(run.startedAt()), ScreenerDtos.timestamp(run.finishedAt()));
    }
}
