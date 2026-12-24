package tw.justin.stockwash.market;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tw.justin.stockwash.macro.MacroIngestionService;
import tw.justin.stockwash.persistence.TrackedSymbol;
import tw.justin.stockwash.persistence.TrackedSymbolRepository;

/**
 * 台股全市場資料唯一的寫入入口：自選股的 /run 端點、每日排程和每日篩選都走這裡，
 * 所以自選股頁面和篩選結果一定用同一份資料。
 *
 * 每個方法處理「一個來源的一天」，已完成的直接跳過，所以中斷後可以從進度繼續。
 * 除了普通股，也會保存自選股裡的其他台股（例如 ETF），但不列入普通股檔數。
 */
@Service
public class MarketDataService {

    private static final Logger log = LoggerFactory.getLogger(MarketDataService.class);

    private final MarketDataClient client;
    private final MarketDataStore store;
    private final MacroIngestionService macroIngestionService;
    private final TrackedSymbolRepository trackedSymbolRepository;
    private final FetchTargets targets;
    private final TransactionTemplate transaction;
    private final MarketLock lock;
    private final Clock clock;

    /** 最近一次股價回應裡的代號（含當天沒有成交的），法人資料要靠它判斷誰該補 0。 */
    private final Map<Exchange, DayCodes> listedCodes = new HashMap<>();
    /** 已試過補資料的自選股，來源沒有這一檔時不要每次都重抓。 */
    private final Set<String> attemptedExtras = new HashSet<>();

    private record DayCodes(LocalDate date, Set<String> codes) {
    }

    public MarketDataService(MarketDataClient client, MarketDataStore store,
            MacroIngestionService macroIngestionService, TrackedSymbolRepository trackedSymbolRepository,
            TransactionTemplate transaction, MarketLock lock, Clock clock, FetchTargets targets) {
        this.targets = targets;
        this.client = client;
        this.store = store;
        this.macroIngestionService = macroIngestionService;
        this.trackedSymbolRepository = trackedSymbolRepository;
        this.transaction = transaction;
        this.lock = lock;
        this.clock = clock;
    }

    /** 自選股（網頁顯示用）。 */
    public List<String> trackedCodes() {
        return trackedSymbolRepository.findByMarketOrderByCodeAsc("TW").stream().map(TrackedSymbol::getCode).toList();
    }

    /** 每天要抓資料的台股：自選股加上啟用中的個股規則（008）。 */
    public List<String> fetchCodes() {
        return targets.codes("TW");
    }

    private Predicate<String> wanted() {
        Set<String> tracked = new HashSet<>(fetchCodes());
        return code -> TwCodes.isCommonStock(code) || tracked.contains(code);
    }

    // ---------------------------------------------------------------- 股價 ----

    /**
     * 確保兩個市場的股價都存好。
     *
     * @return 是不是交易日。兩個市場都沒有資料時回傳 false；日期已經過去才會記錄成非交易日，今天可能只是還沒公布。
     * @throws SourceException 任何一個市場失敗，或只有一個市場有資料
     */
    public boolean ensurePrices(LocalDate date) {
        return lock.call(() -> ensurePricesLocked(date));
    }

    private boolean ensurePricesLocked(LocalDate date) {
        if (store.isTradingDay(date)) {
            return true;
        }
        if (store.isNonTradingDay(date)) {
            return false;
        }
        Map<Exchange, SourceException> missing = new HashMap<>();
        for (Exchange exchange : Exchange.values()) {
            try {
                ensurePrice(exchange, date);
            } catch (SourceException e) {
                if (e.kind() != SourceException.Kind.NO_DATA) {
                    throw e;
                }
                missing.put(exchange, e);
            }
        }
        if (missing.size() == 1) {
            throw missing.values().iterator().next();
        }
        if (missing.isEmpty()) {
            return true;
        }
        if (date.isBefore(LocalDate.now(clock))) {
            transaction.executeWithoutResult(tx -> {
                store.markNoData(MarketSource.TWSE_PRICE, date);
                store.markNoData(MarketSource.TPEX_PRICE, date);
            });
        }
        return false;
    }

    private void ensurePrice(Exchange exchange, LocalDate date) {
        MarketSource source = MarketSource.price(exchange);
        if (store.isComplete(source, date)) {
            return;
        }
        List<MarketRows.Price> rows = fetchPrices(exchange, date);
        List<MarketRows.Price> common = rows.stream().filter(row -> TwCodes.isCommonStock(row.code())).toList();
        requireEnough(source, date, common.size());
        transaction.executeWithoutResult(tx -> {
            store.writePrices(date, rows.stream().filter(row -> row.close() != null).toList());
            store.upsertListings(exchange, date, common);
            store.markComplete(source, date, common.size());
        });
        log.info("{} {} 完成，普通股 {} 檔", source, date, common.size());
    }

    private List<MarketRows.Price> fetchPrices(Exchange exchange, LocalDate date) {
        List<MarketRows.Price> rows = client.prices(exchange, date, wanted());
        listedCodes.put(exchange, new DayCodes(date,
                rows.stream().map(MarketRows.Price::code).collect(Collectors.toCollection(TreeSet::new))));
        return rows;
    }

    private Set<String> listedCodes(Exchange exchange, LocalDate date) {
        DayCodes known = listedCodes.get(exchange);
        if (known == null || !known.date().equals(date)) {
            fetchPrices(exchange, date); // 中斷後接續時，股價已存檔但代號清單不在記憶體
        }
        return listedCodes.get(exchange).codes();
    }

    /** 普通股檔數比最接近的交易日少 10% 以上，視為還沒公布完。 */
    private void requireEnough(MarketSource source, LocalDate date, int count) {
        requireAtLeast(source, date, count, 0.9);
    }

    private void requireAtLeast(MarketSource source, LocalDate date, int count, double ratio) {
        int baseline = store.nearestRowCount(source, date).orElse(count);
        if (count == 0 || count < baseline && count <= baseline * ratio) {
            throw new SourceException(source, SourceException.Kind.INCOMPLETE,
                    date + " 只有 " + count + " 檔，鄰近交易日是 " + baseline + " 檔");
        }
    }

    // ---------------------------------------------------------------- 籌碼 ----

    /** 三大法人。要先有當天的股價。來源沒有列出的股票代表當天沒有法人交易，存 0。 */
    public void ensureInstitutional(Exchange exchange, LocalDate date) {
        lock.run(() -> ensureInstitutionalLocked(exchange, date));
    }

    private void ensureInstitutionalLocked(Exchange exchange, LocalDate date) {
        MarketSource source = MarketSource.institutional(exchange);
        if (store.isComplete(source, date)) {
            return;
        }
        long[] total = new long[4];
        Map<String, MarketRows.Institutional> byCode = client.institutional(exchange, date, wanted(), row -> {
            total[0] += row.foreign();
            total[1] += row.trust();
            total[2] += row.dealer();
            total[3] += row.total();
        }).stream().collect(Collectors.toMap(MarketRows.Institutional::code, row -> row, (a, b) -> b));
        int count = (int) byCode.keySet().stream().filter(TwCodes::isCommonStock).count();
        // 法人表只列出當天有法人交易的股票，檔數本來就會變動，所以門檻放寬到一半
        requireAtLeast(source, date, count, 0.5);

        Set<String> codes = new TreeSet<>(listedCodes(exchange, date));
        codes.addAll(byCode.keySet());
        List<MarketRows.Institutional> rows = codes.stream()
                .map(code -> byCode.getOrDefault(code, new MarketRows.Institutional(code, 0, 0, 0, 0))).toList();
        boolean clearMargin = !store.isComplete(MarketSource.margin(exchange), date);
        transaction.executeWithoutResult(tx -> {
            store.writeInstitutional(date, rows, clearMargin);
            if (exchange == Exchange.TWSE) {
                store.writeMarketInstitutional(date,
                        new MarketRows.Institutional("", total[0], total[1], total[2], total[3]), clearMargin);
            }
            store.markComplete(source, date, count);
        });
        log.info("{} {} 完成，來源列出普通股 {} 檔", source, date, count);
    }

    /** 融資融券。來源沒有列出的股票不能信用交易，維持空值。 */
    public void ensureMargin(Exchange exchange, LocalDate date) {
        lock.run(() -> ensureMarginLocked(exchange, date));
    }

    private void ensureMarginLocked(Exchange exchange, LocalDate date) {
        MarketSource source = MarketSource.margin(exchange);
        if (store.isComplete(source, date)) {
            return;
        }
        long[] total = new long[2];
        List<MarketRows.Margin> rows = client.margin(exchange, date, wanted(), row -> {
            total[0] += row.margin() == null ? 0 : row.margin();
            total[1] += row.marginChange() == null ? 0 : row.marginChange();
        });
        int count = (int) rows.stream().filter(row -> TwCodes.isCommonStock(row.code())).count();
        requireEnough(source, date, count);
        transaction.executeWithoutResult(tx -> {
            store.writeMargin(date, rows);
            if (exchange == Exchange.TWSE) {
                store.writeMarketMargin(date, total[0], total[1]);
            }
            store.markComplete(source, date, count);
        });
        log.info("{} {} 完成，普通股 {} 檔", source, date, count);
    }

    // ---------------------------------------------------------------- 基本面、總經 ----

    public void ensureFundamentals(Exchange exchange, LocalDate date) {
        lock.run(() -> ensureFundamentalsLocked(exchange, date));
    }

    private void ensureFundamentalsLocked(Exchange exchange, LocalDate date) {
        MarketSource valuation = MarketSource.valuation(exchange);
        MarketSource revenue = MarketSource.revenue(exchange);
        if (store.isComplete(valuation, date) && store.isComplete(revenue, date)) {
            return;
        }
        List<MarketRows.Valuation> valuations = client.valuations(exchange, date, wanted());
        int count = (int) valuations.stream().filter(row -> TwCodes.isCommonStock(row.code())).count();
        requireEnough(valuation, date, count);
        List<MarketRows.Revenue> revenues = client.revenues(exchange, wanted());
        transaction.executeWithoutResult(tx -> {
            store.writeFundamentals(date, merge(valuations, revenues));
            store.markComplete(valuation, date, count);
            store.markComplete(revenue, date, revenues.size());
        });
        log.info("{} {} 完成，本益比 {} 檔、月營收 {} 檔", valuation, date, count, revenues.size());
    }

    private static List<MarketDataStore.Fundamental> merge(List<MarketRows.Valuation> valuations,
            List<MarketRows.Revenue> revenues) {
        Map<String, MarketRows.Valuation> valuationByCode = valuations.stream()
                .collect(Collectors.toMap(MarketRows.Valuation::code, row -> row, (a, b) -> b));
        Map<String, MarketRows.Revenue> revenueByCode = revenues.stream()
                .collect(Collectors.toMap(MarketRows.Revenue::code, row -> row, (a, b) -> b));
        Set<String> codes = new TreeSet<>(valuationByCode.keySet());
        codes.addAll(revenueByCode.keySet());
        return codes.stream().map(code -> new MarketDataStore.Fundamental(code, valuationByCode.get(code),
                revenueByCode.get(code))).toList();
    }

    public void ensureMacro(LocalDate date) {
        lock.run(() -> ensureMacroLocked(date));
    }

    private void ensureMacroLocked(LocalDate date) {
        if (store.isComplete(MarketSource.MACRO, date)) {
            return;
        }
        int count;
        try {
            count = macroIngestionService.refresh().size();
        } catch (Exception e) {
            throw new SourceException(MarketSource.MACRO, SourceException.Kind.FAILED, e.getMessage());
        }
        transaction.executeWithoutResult(tx -> store.markComplete(MarketSource.MACRO, date, count));
    }

    // ---------------------------------------------------------------- 自選股裡的非普通股 ----

    /** 自選股的 ETF、存託憑證等標的，如果在當天資料存好之後才加入，全市場資料裡不會有它，這裡單獨補上。 */
    public void fillTrackedExtras(LocalDate date) {
        lock.run(() -> fillTrackedExtrasLocked(date));
    }

    private void fillTrackedExtrasLocked(LocalDate date) {
        List<String> extras = fetchCodes().stream().filter(code -> !TwCodes.isCommonStock(code)).toList();
        Set<String> existing = store.existingCodes("price_history", "trade_date", date, extras);
        Set<String> missing = extras.stream()
                .filter(code -> !existing.contains(code) && attemptedExtras.add(date + " " + code))
                .collect(Collectors.toSet());
        if (missing.isEmpty() || !store.isTradingDay(date)) {
            return;
        }
        for (Exchange exchange : Exchange.values()) {
            List<MarketRows.Price> prices = client.prices(exchange, date, missing::contains);
            Set<String> found = prices.stream().map(MarketRows.Price::code).collect(Collectors.toSet());
            if (found.isEmpty()) {
                continue;
            }
            store.writePrices(date, prices.stream().filter(row -> row.close() != null).toList());
            if (store.isComplete(MarketSource.institutional(exchange), date)) {
                store.writeInstitutional(date, institutionalOf(exchange, date, found), false);
            }
            if (store.isComplete(MarketSource.margin(exchange), date)) {
                store.writeMargin(date, client.margin(exchange, date, found::contains, row -> {
                }));
            }
            if (store.isComplete(MarketSource.valuation(exchange), date)) {
                store.writeFundamentals(date,
                        merge(client.valuations(exchange, date, found::contains), revenuesOf(exchange, found)));
            }
        }
    }

    /** 存託憑證有月營收，ETF 沒有。 */
    private List<MarketRows.Revenue> revenuesOf(Exchange exchange, Set<String> codes) {
        try {
            return client.revenues(exchange, codes::contains);
        } catch (SourceException e) {
            if (e.kind() == SourceException.Kind.NO_DATA) {
                return List.of();
            }
            throw e;
        }
    }

    private Collection<MarketRows.Institutional> institutionalOf(Exchange exchange, LocalDate date,
            Set<String> codes) {
        Map<String, MarketRows.Institutional> rows = new HashMap<>();
        codes.forEach(code -> rows.put(code, new MarketRows.Institutional(code, 0, 0, 0, 0)));
        client.institutional(exchange, date, codes::contains, row -> {
        }).forEach(row -> rows.put(row.code(), row));
        return rows.values();
    }
}
