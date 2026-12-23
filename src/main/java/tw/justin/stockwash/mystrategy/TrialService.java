package tw.justin.stockwash.mystrategy;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.api.ApiException;
import tw.justin.stockwash.job.JobLockStore;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeRecord;
import tw.justin.stockwash.screener.Direction;

/**
 * 試算的排隊與結果（back.md BE7）。
 * <ul>
 * <li>一個背景執行緒，一次只算一個，最多 {@value #MAX_QUEUE} 個等待；滿了回 429 {@code TRIAL_BUSY}。</li>
 * <li>結果只放記憶體，保留最近 {@value #KEEP_FINISHED} 份；服務重啟就沒有了，前端重新送出即可。</li>
 * <li>相同的試算編號（策略、金額、資料日都相同）直接回傳現有的結果或排隊，不計次。</li>
 * <li>每日選股或每週調整開始時，打斷正在算的、清掉排隊並釋放資料（Render 只有 512 MB）。</li>
 * </ul>
 */
@Service
public class TrialService {

    static final int MAX_QUEUE = 5;
    static final int KEEP_FINISHED = 30;
    static final long BUSY_RETRY_SECONDS = 30;
    static final int MAX_PAGE_SIZE = 500;
    private static final Duration STALE_AFTER = Duration.ofMinutes(30);
    private static final String YIELDED = "讓給每日選股或每週調整，請稍後重新送出";

    private static final Logger log = LoggerFactory.getLogger(TrialService.class);

    public enum Status {
        QUEUED, RUNNING, COMPLETED, INTERRUPTED, FAILED
    }

    /** api.md 的 {@code Trial}。 */
    public record Trial(String id, Status status, Integer queueAhead, LocalDate dataDate, long principal,
            Object strategy, TrialSummary.Result result, String message) {
    }

    public record Submission(Trial trial, boolean finished) {
    }

    /** api.md 的 {@code TrialTrade}。 */
    public record TrialTrade(LocalDate dataDate, Direction direction, int rank, String code, String name,
            java.math.BigDecimal shortScore, java.math.BigDecimal midScore, TrialEngine.TradeStatus status,
            LocalDate entryDate, java.math.BigDecimal entryPrice, Long shares, Double amount,
            java.math.BigDecimal targetPrice, java.math.BigDecimal stopPrice, LocalDate exitDate,
            java.math.BigDecimal exitPrice, TrialEngine.ExitReason exitReason, Double adjustmentFactor,
            Integer holdingDays, java.math.BigDecimal netReturnPct, Double profit) {
    }

    public record TradePage(List<TrialTrade> items, int page, int size, long totalItems, int totalPages) {
    }

    private static final Comparator<TradeRecord> TRADE_ORDER = Comparator.comparing(TradeRecord::dataDate)
            .thenComparingInt(TradeRecord::rank).thenComparing(t -> t.direction() == Direction.LONG ? 0 : 1);

    private static final class Entry {
        final String id;
        final LocalDate dataDate;
        final long principal;
        final Object strategy;
        final TrialSpec spec;
        volatile Status status = Status.QUEUED;
        volatile boolean cancelled;
        TrialSummary.Result result;
        List<TradeRecord> trades = List.of();
        String message;

        Entry(String id, LocalDate dataDate, long principal, Object strategy, TrialSpec spec) {
            this.id = id;
            this.dataDate = dataDate;
            this.principal = principal;
            this.strategy = strategy;
            this.spec = spec;
        }

        boolean active() {
            return status == Status.QUEUED || status == Status.RUNNING;
        }
    }

    private final TrialData data;
    private final JobLockStore locks;
    private final MyStrategyProperties properties;
    private final NamedParameterJdbcTemplate jdbc;
    private final TrialRateLimiter limiter;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "my-strategy-trial");
        t.setDaemon(true);
        return t;
    });
    /** 依加入的順序；完成的超過上限就從最舊的刪。 */
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final Deque<Entry> queue = new ArrayDeque<>();

    public TrialService(TrialData data, JobLockStore locks, MyStrategyProperties properties, JdbcTemplate jdbc) {
        this.data = data;
        this.locks = locks;
        this.properties = properties;
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.limiter = new TrialRateLimiter(properties.limitPerMinute(), properties.limitPerHour(),
                properties.globalLimitPerHour(), System::nanoTime);
    }

    /** {@code POST /trials}：檢查參數 → 讓給每日選股 → 資料是否齊全 → 已有結果 → 次數 → 排隊。 */
    public Submission submit(String body, String ip) {
        TrialSpec spec = TrialInput.parseTrial(body);
        if (locks.isHeld(JobLockStore.SCREENER, STALE_AFTER) || locks.isHeld(JobLockStore.TUNING, STALE_AFTER)) {
            throw new ApiException(HttpStatus.CONFLICT, "SCREENER_PRIORITY", "每日選股或每週調整執行中，請稍後再試");
        }
        LocalDate dataDate = data.readyDate().orElseThrow(() -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "DATA_NOT_READY", "試算資料還沒準備好，請稍後再試"));
        String id = TrialInput.trialId(spec, dataDate);
        synchronized (this) {
            Entry existing = entries.get(id);
            if (existing != null && (existing.active() || existing.status == Status.COMPLETED)) {
                return new Submission(view(existing), existing.status == Status.COMPLETED);
            }
            if (queue.size() >= MAX_QUEUE) {
                throw new RetryLaterException(HttpStatus.TOO_MANY_REQUESTS, "TRIAL_BUSY", "目前試算的人太多，請稍後再試",
                        BUSY_RETRY_SECONDS);
            }
            limiter.acquire(ip);
            Entry entry = new Entry(id, dataDate, spec.principal(), TrialInput.rawStrategy(body), spec);
            entries.remove(id);
            entries.put(id, entry);
            queue.addLast(entry);
            worker.execute(this::runNext);
            return new Submission(view(entry), false);
        }
    }

    /** 有正在算或排隊中的試算（007-3 的範本計算會先讓給使用者的試算）。 */
    public synchronized boolean busy() {
        return entries.values().stream().anyMatch(Entry::active);
    }

    public synchronized Trial find(String id) {
        return view(require(id));
    }

    public TradePage trades(String id, int page, int size) {
        if (page < 0) {
            throw new InvalidParameterException("page", "page 不能小於 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidParameterException("size", "size 必須在 1～" + MAX_PAGE_SIZE + " 之間");
        }
        List<TradeRecord> all;
        synchronized (this) {
            all = require(id).trades;
        }
        int from = (int) Math.min((long) page * size, all.size());
        List<TradeRecord> slice = all.subList(from, Math.min(from + size, all.size()));
        Map<String, String> names = names(slice);
        List<TrialTrade> items = new ArrayList<>(slice.size());
        for (TradeRecord t : slice) {
            items.add(new TrialTrade(t.dataDate(), t.direction(), t.rank(), t.code(), names.get(t.code()),
                    t.shortScore(), t.midScore(), t.status(), t.entryDate(), t.entryPrice(), t.shares(), t.amount(),
                    t.targetPrice(), t.stopPrice(), t.exitDate(), t.exitPrice(), t.exitReason(),
                    t.adjustmentFactor(), t.holdingDays(), t.netReturnPct(), t.profit()));
        }
        return new TradePage(items, page, size, all.size(), (all.size() + size - 1) / size);
    }

    /** 每日選股、每週調整開始前呼叫（在它們開始計算之前）。 */
    public void yieldToScreener() {
        synchronized (this) {
            for (Entry e : entries.values()) {
                if (e.status == Status.RUNNING) {
                    e.cancelled = true;
                } else if (e.status == Status.QUEUED) {
                    finish(e, Status.INTERRUPTED, YIELDED);
                }
            }
            queue.clear();
        }
        data.release();
    }

    @Scheduled(fixedDelay = 60_000)
    public void releaseIdleData() {
        data.releaseIfIdle();
    }

    private void runNext() {
        Entry entry;
        synchronized (this) {
            entry = queue.pollFirst();
            if (entry == null) {
                return;
            }
            entry.status = Status.RUNNING;
        }
        long started = System.nanoTime();
        try {
            TrialData.Window window = data.load(entry.dataDate, () -> entry.cancelled);
            TrialEngine.Outcome outcome = TrialEngine.run(window.days(), window.factors(), window.benchmark(),
                    properties.costPct(), entry.spec, () -> entry.cancelled);
            TrialSummary.Result result = TrialSummary.summarize(outcome, entry.spec, properties.costPct());
            List<TradeRecord> trades = new ArrayList<>(outcome.trades());
            trades.sort(TRADE_ORDER);
            synchronized (this) {
                entry.result = result;
                entry.trades = List.copyOf(trades);
                finish(entry, Status.COMPLETED, null);
            }
            log.info("試算 {} 完成：{} 筆，{} 毫秒", entry.id, trades.size(), (System.nanoTime() - started) / 1_000_000);
        } catch (CancellationException e) {
            synchronized (this) {
                finish(entry, Status.INTERRUPTED, YIELDED);
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            log.error("試算 {} 失敗", entry.id, e);
            synchronized (this) {
                finish(entry, Status.FAILED, "試算失敗，請稍後再試");
            }
        }
    }

    private void finish(Entry e, Status status, String message) {
        e.status = status;
        e.message = message;
        long finished = entries.values().stream().filter(x -> !x.active()).count();
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext() && finished > KEEP_FINISHED;) {
            if (!it.next().active()) {
                it.remove();
                finished--;
            }
        }
    }

    private Entry require(String id) {
        Entry e = entries.get(id);
        if (e == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRIAL_NOT_FOUND", "找不到這次試算，可能已過期，請重新送出");
        }
        return e;
    }

    private Trial view(Entry e) {
        Integer ahead = null;
        if (e.status == Status.QUEUED) {
            int n = 0;
            for (Entry q : queue) {
                if (q == e) {
                    break;
                }
                n++;
            }
            boolean running = entries.values().stream().anyMatch(x -> x.status == Status.RUNNING);
            ahead = n + (running ? 1 : 0);
        }
        return new Trial(e.id, e.status, ahead, e.dataDate, e.principal, e.strategy,
                e.status == Status.COMPLETED ? e.result : null, e.message);
    }

    private Map<String, String> names(List<TradeRecord> trades) {
        Map<String, String> names = new HashMap<>();
        if (trades.isEmpty()) {
            return names;
        }
        List<String> codes = trades.stream().map(TradeRecord::code).distinct().toList();
        jdbc.query("SELECT code, name FROM stock_listing WHERE code IN (:codes)",
                new MapSqlParameterSource("codes", codes), rs -> {
                    names.put(rs.getString(1), rs.getString(2));
                });
        return names;
    }
}
