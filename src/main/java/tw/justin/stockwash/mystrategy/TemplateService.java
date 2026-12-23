package tw.justin.stockwash.mystrategy;

import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tw.justin.stockwash.job.JobLockStore;

/**
 * 策略範本（back.md BE12、BE13，api.md 的 {@code TemplateList}）。
 * <ul>
 * <li>範本存在資料表，用管理憑證整份取代；增減範本不必改程式或重新部署。</li>
 * <li>每份範本在 {@link TemplateInput#PRINCIPALS} 四種金額的試算結果先算好存檔，首頁不用等試算。
 * 匯入後立刻算；之後每 {@value #CHECK_MINUTES} 分鐘檢查試算資料有沒有新的一天（快照完成後），有就重算。</li>
 * <li>沒有範本時仍提供同期大盤（Josh 12/21 決定）。</li>
 * <li>使用者的試算有在算或排隊時先等它算完，不同時跑（Render 只有 0.1 核）。</li>
 * <li>每日選股、每週調整、快照更新執行中不算，執行中遇到就停下，下次再算。新結果完成前繼續提供舊的。</li>
 * </ul>
 */
@Service
public class TemplateService {

    static final long CHECK_MINUTES = 15;
    static final long WAIT_FOR_TRIALS_MINUTES = 10;
    private static final Duration STALE_AFTER = Duration.ofMinutes(10);
    /** 停止檢查最多隔多久查一次資料庫的鎖。 */
    private static final long LOCK_CHECK_NANOS = 2_000_000_000L;

    private static final Logger log = LoggerFactory.getLogger(TemplateService.class);

    /** api.md 的 {@code TemplateList}。 */
    public record TemplateList(LocalDate dataDate, List<Long> principals, List<Template> templates, JsonNode benchmark,
            String disclaimer) {
    }

    /** api.md 的 {@code Template}。 */
    public record Template(String id, String name, String tagline, String horizon, JsonNode strategy,
            JsonNode validation, List<PrincipalResult> results) {
    }

    public record PrincipalResult(long principal, JsonNode result) {
    }

    /** api.md 的 {@code benchmark}。 */
    public record Benchmark(String name, Double returnPct, List<Point> daily) {
    }

    public record Point(LocalDate date, double returnPct) {
    }

    private final TemplateStore store;
    private final TrialData data;
    private final JobLockStore locks;
    private final MyStrategyProperties properties;
    private final TrialService trials;
    private final JsonMapper json;
    private final boolean schedulerEnabled;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "my-strategy-templates");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean queued = new AtomicBoolean();
    private volatile boolean forceNext;
    private volatile TemplateList cached;
    private volatile long lastCheck;
    /** 測試可以縮短。 */
    volatile long waitForTrialsNanos = WAIT_FOR_TRIALS_MINUTES * 60_000_000_000L;

    public TemplateService(TemplateStore store, TrialData data, JobLockStore locks, MyStrategyProperties properties,
            TrialService trials, JsonMapper json, @Value("${stockwash.scheduler.enabled:true}") boolean schedulerEnabled) {
        this.store = store;
        this.data = data;
        this.locks = locks;
        this.properties = properties;
        this.trials = trials;
        this.json = json;
        this.schedulerEnabled = schedulerEnabled;
        this.lastCheck = System.nanoTime();
    }

    // ---------------------------------------------------------------- API ----

    /** {@code GET /templates}：讀記憶體；隔一段時間順便在背景檢查要不要重算（QA 沒開排程時也會更新）。 */
    public TemplateList list() {
        if (System.nanoTime() - lastCheck > CHECK_MINUTES * 60_000_000_000L) {
            requestCompute(false);
        }
        TemplateList current = cached;
        if (current == null) {
            current = build();
            cached = current;
        }
        return current;
    }

    /** {@code POST /templates}：整份取代，任一份不合格就整份拒絕；之後在背景算結果。 */
    public TemplateList replace(String body) {
        List<TemplateInput.Parsed> templates = TemplateInput.parse(body);
        store.replaceAll(templates);
        cached = null;
        log.info("匯入範本 {} 份：{}", templates.size(), templates.stream().map(TemplateInput.Parsed::id).toList());
        requestCompute(true);
        return list();
    }

    @Scheduled(fixedDelay = CHECK_MINUTES * 60_000, initialDelay = 120_000)
    public void scheduledCheck() {
        if (schedulerEnabled) {
            requestCompute(false);
        }
    }

    /** 交給背景執行緒；已經在排隊就不重複排。 */
    void requestCompute(boolean force) {
        lastCheck = System.nanoTime();
        if (force) {
            forceNext = true;
        }
        if (queued.compareAndSet(false, true)) {
            worker.execute(() -> {
                queued.set(false);
                boolean f = forceNext;
                forceNext = false;
                try {
                    compute(f);
                } catch (RuntimeException | OutOfMemoryError e) {
                    log.error("範本結果計算失敗", e);
                }
            });
        }
    }

    // ---------------------------------------------------------------- 計算 ----

    /**
     * 算全部範本的結果並存檔。
     *
     * @param force 範本剛匯入；否則只有試算資料有新的一天才算
     * @return 有沒有算
     */
    boolean compute(boolean force) {
        if (!waitForTrials()) {
            log.info("使用者的試算一直在排隊，範本結果稍後再算");
            if (force) {
                forceNext = true;
            }
            return false;
        }
        if (busy()) {
            log.info("每日選股、每週調整或快照更新執行中，範本結果稍後再算");
            if (force) {
                forceNext = true;
            }
            return false;
        }
        Optional<LocalDate> ready = data.readyDate();
        if (ready.isEmpty()) {
            return false;
        }
        LocalDate dataDate = ready.get();
        List<TemplateStore.Row> rows = store.list();
        Optional<TemplateStore.State> state = store.state();
        boolean current = state.isPresent() && state.get().dataDate().equals(dataDate)
                && rows.stream().allMatch(r -> dataDate.equals(r.resultDate())
                        && r.results().keySet().containsAll(TemplateInput.PRINCIPALS));
        if (current && !force) {
            return false;
        }
        long started = System.nanoTime();
        BooleanSupplier cancelled = cancelWhenBusy();
        try {
            TrialData.Window window = data.load(dataDate, cancelled);
            String benchmark = json.writeValueAsString(benchmark(window));
            Map<String, Map<Long, String>> results = new LinkedHashMap<>();
            for (TemplateStore.Row row : rows) {
                com.fasterxml.jackson.databind.JsonNode strategy = TemplateParsing.read(row.template().strategyJson());
                Map<Long, String> byPrincipal = new LinkedHashMap<>();
                for (long principal : TemplateInput.PRINCIPALS) {
                    if (!waitForTrials()) {
                        throw new CancellationException("使用者的試算一直在排隊");
                    }
                    TrialSpec spec = TrialInput.parseStrategy(strategy, "strategy.", principal);
                    TrialEngine.Outcome outcome = TrialEngine.run(window.days(), window.factors(), window.benchmark(),
                            properties.costPct(), spec, cancelled);
                    byPrincipal.put(principal, json.writeValueAsString(TrialSummary.summarize(outcome, spec,
                            properties.costPct())));
                }
                results.put(row.template().id(), byPrincipal);
            }
            store.saveResults(dataDate, benchmark, results);
            cached = null;
            log.info("範本結果算好（資料日 {}）：{} 份範本，{} 毫秒", dataDate, rows.size(),
                    (System.nanoTime() - started) / 1_000_000);
            return true;
        } catch (CancellationException e) {
            log.info("範本結果計算讓給每日選股或每週調整，下次再算");
            if (force) {
                forceNext = true;
            }
            return false;
        }
    }

    /** 同期大盤（含股利）：試算期間每天相對第一個選股日的漲跌幅。 */
    static Benchmark benchmark(TrialData.Window window) {
        TrialDays days = window.days();
        BigDecimal base = window.benchmark().get(days.date(0));
        if (base == null || base.signum() <= 0) {
            return new Benchmark(TrialSummary.BENCHMARK_NAME, null, List.of());
        }
        List<Point> daily = new ArrayList<>();
        BigDecimal last = base;
        for (int i = 0; i < days.size(); i++) {
            BigDecimal index = window.benchmark().get(days.date(i));
            last = index != null ? index : last;
            daily.add(new Point(days.date(i), last.divide(base, 10, RoundingMode.HALF_UP).subtract(BigDecimal.ONE)
                    .multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP).doubleValue()));
        }
        return new Benchmark(TrialSummary.BENCHMARK_NAME, daily.get(daily.size() - 1).returnPct(), daily);
    }

    /**
     * Render 只有 0.1 核：使用者的試算有在算或排隊時先等，不和它同時跑。
     *
     * @return false 代表等了 {@value #WAIT_FOR_TRIALS_MINUTES} 分鐘仍在忙，這次不算
     */
    private boolean waitForTrials() {
        long until = System.nanoTime() + waitForTrialsNanos;
        while (trials.busy()) {
            if (System.nanoTime() > until) {
                return false;
            }
            try {
                Thread.sleep(Math.min(2000, Math.max(1, waitForTrialsNanos / 1_000_000)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private boolean busy() {
        return locks.isHeld(JobLockStore.SCREENER, STALE_AFTER) || locks.isHeld(JobLockStore.TUNING, STALE_AFTER)
                || locks.isHeld(JobLockStore.SNAPSHOT, STALE_AFTER);
    }

    /** 試算引擎每天都會問一次，所以最多每 2 秒才查一次資料庫。 */
    private BooleanSupplier cancelWhenBusy() {
        long[] checkedAt = { System.nanoTime() };
        boolean[] stop = { false };
        return () -> {
            if (!stop[0] && System.nanoTime() - checkedAt[0] > LOCK_CHECK_NANOS) {
                checkedAt[0] = System.nanoTime();
                stop[0] = locks.isHeld(JobLockStore.SCREENER, STALE_AFTER)
                        || locks.isHeld(JobLockStore.TUNING, STALE_AFTER);
            }
            return stop[0];
        };
    }

    // ---------------------------------------------------------------- 讀取 ----

    private TemplateList build() {
        Optional<TemplateStore.State> state = store.state();
        List<Template> templates = new ArrayList<>();
        for (TemplateStore.Row row : store.list()) {
            List<PrincipalResult> results = new ArrayList<>();
            for (long principal : TemplateInput.PRINCIPALS) {
                String result = row.results().get(principal);
                if (result != null) {
                    results.add(new PrincipalResult(principal, json.readTree(result)));
                }
            }
            TemplateInput.Parsed t = row.template();
            templates.add(new Template(t.id(), t.name(), t.tagline(), t.horizon(), json.readTree(t.strategyJson()),
                    json.readTree(t.validationJson()), results));
        }
        return new TemplateList(state.map(TemplateStore.State::dataDate).orElse(null), TemplateInput.PRINCIPALS,
                templates, state.map(s -> json.readTree(s.benchmarkJson())).orElse(null), TrialSummary.DISCLAIMER);
    }

    /** 測試用：下次讀取時重讀資料庫。 */
    void forget() {
        cached = null;
    }

    /** 測試用：等背景的計算做完。 */
    void awaitIdle() throws InterruptedException {
        try {
            worker.submit(() -> {
            }).get();
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    /** 範本內的策略是匯入時檢查過的 JSON，用和 {@code TrialInput} 相同的解析器讀回。 */
    static final class TemplateParsing {
        private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
                new com.fasterxml.jackson.databind.ObjectMapper();

        private TemplateParsing() {
        }

        static com.fasterxml.jackson.databind.JsonNode read(String text) {
            try {
                return JSON.readTree(text);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException("範本內容不是正確的 JSON", e);
            }
        }
    }
}
