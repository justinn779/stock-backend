package tw.justin.stockwash.mystrategy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.market.EventReportClient;
import tw.justin.stockwash.market.EventReportClient.Report;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.market.MarketHttpClient;

/**
 * 抓公司事件存進資料表（BE1）。第一次補一年，之後每次從上次抓到的地方往後抓，並重抓最近 10 天，官方更正才會更新。
 * 補歷史一次一季，使用長逾時與重試。任何一段失敗就丟出例外、不更新進度，下次從同一段重抓。
 */
@Service
public class CorporateEventSync {

    private static final Logger log = LoggerFactory.getLogger(CorporateEventSync.class);

    /** 第一次補多少天的歷史（日曆天，約 260 個交易日加上持有期間）。 */
    static final int HISTORY_DAYS = 400;
    /** 每次重抓最近幾天。 */
    static final int REFETCH_DAYS = 10;
    /** 一次請求涵蓋幾個月。 */
    static final int WINDOW_MONTHS = 3;

    private final EventReportClient client;
    private final MarketHttpClient http;
    private final CorporateEventStore store;

    public CorporateEventSync(EventReportClient client, MarketHttpClient http, CorporateEventStore store) {
        this.client = client;
        this.http = http;
        this.store = store;
    }

    /** @return 這次寫入的事件筆數 */
    public int syncThrough(LocalDate dataDate, BooleanSupplier cancelled) {
        return http.patiently(() -> {
            int total = 0;
            for (Report report : Report.values()) {
                for (Exchange exchange : Exchange.values()) {
                    if (report.supports(exchange)) {
                        total += syncOne(report, exchange, dataDate, cancelled);
                    }
                }
            }
            return total;
        }, cancelled);
    }

    private int syncOne(Report report, Exchange exchange, LocalDate dataDate, BooleanSupplier cancelled) {
        String key = progressKey(report, exchange);
        LocalDate from = startFor(store.fetchedThrough(key).orElse(null), dataDate);
        int total = 0;
        for (LocalDate[] window : windows(from, dataDate)) {
            if (cancelled.getAsBoolean()) {
                break;
            }
            EventType type = EventType.valueOf(report.name());
            List<CorporateEvent> events = new ArrayList<>();
            for (EventReportClient.Table table : client.fetch(report, exchange, window[0], window[1])) {
                events.addAll(EventTableReader.read(type, table.fields(), table.rows(), EventTableReader.codesFor(type)));
            }
            store.replace(exchange, type, window[0], window[1], events);
            store.markFetched(key, window[1]);
            total += events.size();
        }
        log.info("公司事件 {} {}：{} 起寫入 {} 筆", report, exchange, from, total);
        return total;
    }

    /** 所有來源都抓到的那一天；有任何來源從沒抓過時是空的。 */
    public java.util.Optional<LocalDate> fetchedThroughAll() {
        LocalDate min = null;
        for (Report report : Report.values()) {
            for (Exchange exchange : Exchange.values()) {
                if (!report.supports(exchange)) {
                    continue;
                }
                java.util.Optional<LocalDate> d = store.fetchedThrough(progressKey(report, exchange));
                if (d.isEmpty()) {
                    return java.util.Optional.empty();
                }
                min = min == null || d.get().isBefore(min) ? d.get() : min;
            }
        }
        return java.util.Optional.ofNullable(min);
    }

    /** 每個來源都已抓到資料日（含）。 */
    public boolean isCurrent(LocalDate dataDate) {
        for (Report report : Report.values()) {
            for (Exchange exchange : Exchange.values()) {
                if (report.supports(exchange) && store.fetchedThrough(progressKey(report, exchange))
                        .map(d -> d.isBefore(dataDate)).orElse(true)) {
                    return false;
                }
            }
        }
        return true;
    }

    static String progressKey(Report report, Exchange exchange) {
        return exchange + "_" + report;
    }

    /** 從上次抓到的那天往前 10 天開始；沒有紀錄就補一年。 */
    static LocalDate startFor(LocalDate fetchedThrough, LocalDate dataDate) {
        LocalDate earliest = dataDate.minusDays(HISTORY_DAYS);
        if (fetchedThrough == null) {
            return earliest;
        }
        LocalDate from = fetchedThrough.minusDays(REFETCH_DAYS);
        return from.isBefore(earliest) ? earliest : from;
    }

    /** 切成一段一季，兩端都含。 */
    static List<LocalDate[]> windows(LocalDate from, LocalDate to) {
        List<LocalDate[]> windows = new ArrayList<>();
        for (LocalDate start = from; !start.isAfter(to);) {
            LocalDate end = start.plusMonths(WINDOW_MONTHS).minusDays(1);
            if (end.isAfter(to)) {
                end = to;
            }
            windows.add(new LocalDate[] { start, end });
            start = end.plusDays(1);
        }
        return windows;
    }
}
