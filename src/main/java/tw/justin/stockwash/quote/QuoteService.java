package tw.justin.stockwash.quote;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.persistence.SmartOrderRuleRepository;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;
import tw.justin.stockwash.quote.QuoteStore.DailyClose;
import tw.justin.stockwash.schedule.MarketHoursService;

/**
 * 即時報價：最新的一份放在記憶體，需要時在背景抓取。
 *
 * <p>全站共用一個抓取執行緒，和排程、每日選股的鎖無關，不會互相等待。
 */
@Service
public class QuoteService {

    public static final List<String> MARKETS = List.of("TW", "US");

    private static final Logger log = LoggerFactory.getLogger(QuoteService.class);
    private static final Duration REFRESH_INTERVAL = Duration.ofSeconds(60);
    private static final Duration MANUAL_INTERVAL = Duration.ofSeconds(10);
    private static final Duration ROUND_LIMIT = Duration.ofSeconds(40);
    /** 按「更新」最多等多久：可能要先等進行中的那一輪，再等自己的兩輪。 */
    private static final Duration MANUAL_WAIT = Duration.ofSeconds(90);
    private static final Duration CLEANUP_INTERVAL = Duration.ofDays(1);
    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(1);
    /** 日線往前看幾天，足以跨過最長的連假。 */
    private static final int DAILY_LOOKBACK_DAYS = 30;

    private record Feeds(QuoteFeed primary, QuoteFeed check) {
    }

    /** 一個市場的抓取狀態，只在 synchronized (this) 內讀寫。時間是經過時間，不受 QA 固定時鐘影響。 */
    private static final class Round {
        Long startedAt;
        Long finishedAt;
        CompletableFuture<Void> running;
    }

    private final Map<String, Feeds> feeds;
    private final QuoteStore store;
    private final QuoteViewer viewer;
    private final MarketHoursService hours;
    private final TrackedSymbolRepository symbols;
    private final SmartOrderRuleRepository rules;
    private final Clock clock;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "quote-refresh");
        thread.setDaemon(true);
        return thread;
    });

    private final Map<String, Round> rounds = Map.of("TW", new Round(), "US", new Round());
    private final Map<String, LiveQuote> live = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastSeen = new ConcurrentHashMap<>();
    /** 各來源上次存檔的內容，沒有變就不重複存。只有抓取執行緒使用。 */
    private final Map<String, SourceQuote> savedRaw = new HashMap<>();
    private Long cleanedAt;
    /** 啟動後已經從來源拿到過資料的市場。還沒有時，過期的報價是「後端剛啟動」造成的。 */
    private final Set<String> fetchedSinceStart = ConcurrentHashMap.newKeySet();
    private boolean loaded;
    private LongSupplier elapsedNanos = System::nanoTime;

    public QuoteService(FugleQuoteFeed fugle, MisQuoteFeed mis, YahooQuoteFeed yahoo, AlpacaQuoteFeed alpaca,
            QuoteStore store, QuoteViewer viewer, MarketHoursService hours, TrackedSymbolRepository symbols,
            SmartOrderRuleRepository rules, Clock clock) {
        this.feeds = Map.of("TW", new Feeds(fugle, mis), "US", new Feeds(yahoo, alpaca));
        this.store = store;
        this.viewer = viewer;
        this.hours = hours;
        this.symbols = symbols;
        this.rules = rules;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 讀取 ----

    /** 每檔追蹤中的股票都有一筆。只讀現有資料，不等待也不觸發抓取。 */
    public Map<TrackedSymbol, QuoteView> views(String market) {
        ensureLoaded();
        Map<TrackedSymbol, QuoteView> result = new LinkedHashMap<>();
        for (String each : MARKETS) {
            if (market != null && !each.equalsIgnoreCase(market)) {
                continue;
            }
            List<TrackedSymbol> tracked = symbols.findByMarketOrderByCodeAsc(each);
            Map<String, QuoteView> views = views(each, tracked.stream().map(TrackedSymbol::getCode).toList());
            tracked.forEach(symbol -> result.put(symbol, views.get(symbol.getCode())));
        }
        return result;
    }

    /** 單一股票，給智慧單使用。 */
    public QuoteView view(String market, String code) {
        ensureLoaded();
        return views(market.toUpperCase(), List.of(code)).get(code);
    }

    private Map<String, QuoteView> views(String market, List<String> codes) {
        LocalDate from = hours.today(market).minusDays(DAILY_LOOKBACK_DAYS);
        Map<String, List<DailyClose>> closes = store.dailyCloses(codes, from);
        Supplier<Map<LocalDate, Boolean>> twDays = new Supplier<>() {
            private Map<LocalDate, Boolean> days;

            @Override
            public Map<LocalDate, Boolean> get() {
                if (days == null) {
                    days = store.knownTwDays(from);
                }
                return days;
            }
        };
        Map<String, QuoteView> result = new HashMap<>();
        for (String code : codes) {
            result.put(code, viewer.view(market, code, live.get(key(market, code)), lastSeen.get(key(market, code)),
                    closes.getOrDefault(code, List.of()), twDays));
        }
        return result;
    }

    // ---------------------------------------------------------------- 抓取 ----

    /**
     * 需要時才在背景抓取，立刻返回：盤中一律更新；其他時間只補還沒有報價或還沒有收盤價的股票。
     * 距離上次嘗試不到 60 秒就什麼都不做。
     *
     * @return 這一輪（或正在進行的那一輪）完成時完成；沒有要抓的就是已完成的
     */
    public CompletableFuture<Void> refreshIfDue(String market) {
        ensureLoaded();
        Round round = rounds.get(market);
        synchronized (this) {
            if (round.running != null) {
                return round.running;
            }
            if (!elapsed(round.startedAt, REFRESH_INTERVAL)) {
                return CompletableFuture.completedFuture(null);
            }
        }
        List<String> codes = trackedCodes(market);
        if (!hours.isOpen(market)) {
            Instant closeReady = MarketHoursService.closeReadyAt(market, hours.lastClosedWeekday(market));
            codes = codes.stream().filter(code -> {
                Instant seen = lastSeen.get(key(market, code));
                return seen == null || seen.isBefore(closeReady);
            }).toList();
        }
        return codes.isEmpty() ? CompletableFuture.completedFuture(null)
                : start(market, codes, REFRESH_INTERVAL, false);
    }

    /**
     * 新增自選股或啟用規則時，立刻在背景抓那一檔一次，不必等下一輪（最多約 90 秒）。
     * 和一般抓取共用同一個執行緒、逾時與來源規則，不影響 60 秒的間隔。
     */
    public void refreshNew(String market, String code) {
        ensureLoaded();
        String upper = market.toUpperCase();
        worker.execute(() -> {
            try {
                refresh(upper, List.of(code.trim().toUpperCase()));
            } catch (RuntimeException e) {
                log.error("抓取 {} {} 的報價失敗", upper, code, e);
            }
        });
    }

    /** 網頁的「更新」按鈕：等抓取完成才返回。正在抓就等那一輪，10 秒內抓過就不再抓。 */
    public void refreshNow() {
        ensureLoaded();
        List<CompletableFuture<Void>> running = new ArrayList<>();
        for (String market : MARKETS) {
            List<String> codes = trackedCodes(market);
            if (!codes.isEmpty()) {
                running.add(start(market, codes, MANUAL_INTERVAL, true));
            }
        }
        try {
            CompletableFuture.allOf(running.toArray(CompletableFuture[]::new))
                    .get(MANUAL_WAIT.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            log.warn("等待報價抓取沒有完成，先回傳現有資料：{}", e.toString());
        }
    }

    private synchronized CompletableFuture<Void> start(String market, List<String> codes, Duration interval,
            boolean fromFinish) {
        Round round = rounds.get(market);
        if (round.running != null) {
            return round.running;
        }
        if (!elapsed(fromFinish ? round.finishedAt : round.startedAt, interval)) {
            return CompletableFuture.completedFuture(null);
        }
        round.startedAt = elapsedNanos.getAsLong();
        CompletableFuture<Void> done = new CompletableFuture<>();
        round.running = done;
        worker.execute(() -> {
            try {
                refresh(market, codes);
            } catch (RuntimeException e) {
                log.error("更新 {} 報價失敗", market, e);
            } finally {
                synchronized (this) {
                    round.finishedAt = elapsedNanos.getAsLong();
                    round.running = null;
                }
                done.complete(null);
            }
        });
        return done;
    }

    private boolean elapsed(Long since, Duration interval) {
        return since == null || elapsedNanos.getAsLong() - since >= interval.toNanos();
    }

    private void refresh(String market, List<String> codes) {
        Instant now = clock.instant();
        boolean open = hours.isOpen(market);
        Deadline deadline = Deadline.in(ROUND_LIMIT);
        Feeds pair = feeds.get(market);
        // 檢查來源整批一次請求，先抓；主要來源每檔一次，用剩下的時間
        Map<String, SourceQuote> check = fetch(pair.check(), codes, deadline, now);
        Map<String, SourceQuote> primary = fetch(pair.primary(), codes, deadline, now);
        if (!check.isEmpty() || !primary.isEmpty()) {
            fetchedSinceStart.add(market);
        }

        List<LiveQuote> changed = new ArrayList<>();
        List<LiveQuote> confirmed = new ArrayList<>();
        for (String code : codes) {
            SourceQuote first = primary.get(code);
            SourceQuote second = check.get(code);
            LiveQuote before = live.get(key(market, code));
            LiveQuote after = QuotePicker.pick(market, code, first, second, now, open);
            if (after == null || before != null && after.tradeDate().isBefore(before.tradeDate())) {
                if (confirmsNoTrade(first, before) || confirmsNoTrade(second, before)) {
                    lastSeen.put(key(market, code), now);
                }
                continue;
            }
            after = keepReference(after, before);
            live.put(key(market, code), after);
            lastSeen.put(key(market, code), now);
            if (!after.sameAs(before)) {
                changed.add(after);
            } else if (after.isClosePrice() && !before.isClosePrice()) {
                confirmed.add(after);
            }
            logDelay(market, open, first, second);
        }
        log.info("{} 報價更新完成：{} 檔，{} {} 檔，{} {} 檔", market, codes.size(), pair.primary().origin(),
                primary.size(), pair.check().origin(), check.size());
        save(market, now, primary, check, changed, confirmed);
    }

    private Map<String, SourceQuote> fetch(QuoteFeed feed, List<String> codes, Deadline deadline, Instant now) {
        try {
            Map<String, SourceQuote> result = new HashMap<>(feed.fetch(codes, deadline));
            // 開盤前來源可能把昨天的成交時間配上今天的日期，變成未來的時間
            result.replaceAll((code, q) -> q.hasTrade() && q.tradeTime().isAfter(now.plus(CLOCK_TOLERANCE))
                    ? new SourceQuote(code, q.origin(), null, null, q.reference(), q.referenceDate()) : q);
            return result;
        } catch (RuntimeException e) {
            log.warn("{} 抓取失敗：{}", feed.origin(), e.getMessage());
            return Map.of();
        }
    }

    /** 來源認得這一檔，而且已經換到新的交易日，只是還沒有成交。 */
    private static boolean confirmsNoTrade(SourceQuote quote, LiveQuote before) {
        return quote != null && !quote.hasTrade() && quote.referenceDate() != null
                && (before == null || quote.referenceDate().isAfter(before.tradeDate()));
    }

    /** 這次沒拿到基準時，沿用同一個交易日先前拿到的。 */
    private static LiveQuote keepReference(LiveQuote after, LiveQuote before) {
        if (after.reference() != null || before == null || before.reference() == null
                || !before.tradeDate().equals(after.tradeDate())) {
            return after;
        }
        return new LiveQuote(after.market(), after.code(), after.source(), after.price(), after.tradeDate(),
                after.tradeTime(), after.fetchedAt(), after.sourceCount(), after.checkSource(),
                after.deviationPct(), after.checkTradeTime(), before.reference(), before.referenceType());
    }

    /** 上線後用來確認 Yahoo 在美股盤中延遲多久。 */
    private static void logDelay(String market, boolean open, SourceQuote yahoo, SourceQuote alpaca) {
        if (open && "US".equals(market) && yahoo != null && yahoo.hasTrade() && alpaca != null
                && alpaca.hasTrade()) {
            log.info("美股 {} 成交時間：Yahoo {}，Alpaca {}，相差 {} 秒", yahoo.code(), yahoo.tradeTime(),
                    alpaca.tradeTime(), Duration.between(yahoo.tradeTime(), alpaca.tradeTime()).toSeconds());
        }
    }

    /** 存檔失敗不影響網頁看到的報價。 */
    private void save(String market, Instant now, Map<String, SourceQuote> primary, Map<String, SourceQuote> check,
            List<LiveQuote> changed, List<LiveQuote> confirmed) {
        try {
            List<SourceQuote> raw = new ArrayList<>(primary.values());
            raw.addAll(check.values());
            raw.removeIf(q -> !q.hasTrade() || q.equals(savedRaw.get(rawKey(market, q))));
            if (!raw.isEmpty()) {
                store.saveRaw(market, raw, now);
                raw.forEach(q -> savedRaw.put(rawKey(market, q), q));
            }
            if (!changed.isEmpty()) {
                store.saveAdopted(changed);
            }
            if (!confirmed.isEmpty()) {
                store.confirmClose(confirmed);
            }
            if (elapsed(cleanedAt, CLEANUP_INTERVAL)) {
                store.deleteOld(now);
                cleanedAt = elapsedNanos.getAsLong();
            }
        } catch (RuntimeException e) {
            log.error("儲存 {} 報價失敗", market, e);
        }
    }

    // ---------------------------------------------------------------- 其他 ----

    /** 自選股加上啟用中個股規則的股票。規則的股票不會出現在 GET /api/quotes，但條件通知要用。 */
    private List<String> trackedCodes(String market) {
        Set<String> codes = new TreeSet<>();
        symbols.findByMarketOrderByCodeAsc(market).forEach(symbol -> codes.add(symbol.getCode()));
        for (SmartOrderRule rule : rules.findByActiveTrue()) {
            if ("STOCK".equalsIgnoreCase(rule.getScope()) && market.equalsIgnoreCase(rule.getMarket())
                    && rule.getCode() != null && !rule.getCode().isBlank()) {
                codes.add(rule.getCode().trim().toUpperCase());
            }
        }
        return List.copyOf(codes);
    }

    /** 啟動後有沒有從任何來源拿到過這個市場的資料。 */
    public boolean hasFetchedSinceStart(String market) {
        return fetchedSinceStart.contains(market.toUpperCase());
    }

    private synchronized void ensureLoaded() {
        if (!loaded) {
            for (LiveQuote quote : store.latest()) {
                live.put(key(quote.market(), quote.code()), quote);
                lastSeen.put(key(quote.market(), quote.code()), quote.fetchedAt());
            }
            loaded = true;
        }
    }

    private static String key(String market, String code) {
        return market + ":" + code;
    }

    private static String rawKey(String market, SourceQuote quote) {
        return key(market, quote.code()) + ":" + quote.origin();
    }

    /** 測試用：忘掉記憶體裡的一切，等於重新啟動。 */
    synchronized void restart(LongSupplier elapsed) {
        live.clear();
        lastSeen.clear();
        savedRaw.clear();
        rounds.values().forEach(round -> {
            round.startedAt = null;
            round.finishedAt = null;
        });
        cleanedAt = null;
        fetchedSinceStart.clear();
        loaded = false;
        elapsedNanos = elapsed;
    }

    /** 測試用：等背景抓取結束。 */
    void awaitIdle() {
        List<CompletableFuture<Void>> running;
        synchronized (this) {
            running = rounds.values().stream().map(r -> r.running).filter(Objects::nonNull).toList();
        }
        running.forEach(CompletableFuture::join);
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
