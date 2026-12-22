package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tw.justin.stockwash.market.EventReportClient;
import tw.justin.stockwash.market.EventReportClient.Report;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.market.MarketSource;
import tw.justin.stockwash.market.SourceException;

/** 也驗證 V20 在 H2 上能執行。 */
@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:events;DB_CLOSE_DELAY=-1",
        "stockwash.scheduler.enabled=false" })
class CorporateEventSyncTest {

    private static final LocalDate DATA_DATE = LocalDate.of(2026, 12, 18);
    private static final List<String> FIELDS = List.of("資料日期", "股票代號", "股票名稱", "除權息前收盤價", "除權息參考價");

    @MockitoBean
    EventReportClient client;
    @Autowired
    CorporateEventSync sync;
    @Autowired
    CorporateEventStore store;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM corporate_event");
        jdbc.update("DELETE FROM corporate_event_progress");
        when(client.fetch(any(), any(), any(), any())).thenReturn(List.of());
    }

    private static EventReportClient.Table dividend(String date, String code, String before, String ref) {
        return new EventReportClient.Table(FIELDS, List.of(List.of(date, code, "x", before, ref)));
    }

    @Test
    void firstRunBackfillsAYearByQuarterAndRecordsProgress() {
        when(client.fetch(eq(Report.DIVIDEND), eq(Exchange.TWSE), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            LocalDate d = LocalDate.of(2026, 7, 1);
            return !d.isBefore(from) && !d.isAfter(to) ? List.of(dividend("115/07/01", "2330", "100", "95")) : List.of();
        });
        sync.syncThrough(DATA_DATE, () -> false);
        assertThat(store.between(DATA_DATE.minusYears(2), DATA_DATE)).extracting(CorporateEvent::code)
                .containsExactly("2330");
        assertThat(store.fetchedThrough("TWSE_DIVIDEND")).contains(DATA_DATE);
        assertThat(store.fetchedThrough("TPEX_DIVIDEND")).contains(DATA_DATE);
        assertThat(store.fetchedThrough("TPEX_SPLIT")).isEmpty();
    }

    @Test
    void replaceOnlyTouchesTheSameExchange() {
        store.markFetched("TWSE_DIVIDEND", DATA_DATE.minusDays(1));
        store.replace(Exchange.TWSE, EventType.DIVIDEND, DATA_DATE.minusDays(3), DATA_DATE.minusDays(3), List.of(
                new CorporateEvent("2330", DATA_DATE.minusDays(3), EventType.DIVIDEND, new java.math.BigDecimal("100"),
                        new java.math.BigDecimal("90"))));
        store.replace(Exchange.TPEX, EventType.DIVIDEND, DATA_DATE.minusDays(3), DATA_DATE.minusDays(3), List.of(
                new CorporateEvent("8299", DATA_DATE.minusDays(3), EventType.DIVIDEND, new java.math.BigDecimal("500"),
                        new java.math.BigDecimal("490"))));
        // 官方把 2330 的參考價更正成 95；只重抓上市，上櫃的事件要留著
        store.replace(Exchange.TWSE, EventType.DIVIDEND, DATA_DATE.minusDays(11), DATA_DATE, List.of(
                new CorporateEvent("2330", DATA_DATE.minusDays(3), EventType.DIVIDEND, new java.math.BigDecimal("100"),
                        new java.math.BigDecimal("95"))));
        assertThat(store.between(DATA_DATE.minusDays(5), DATA_DATE)).extracting(e -> e.code() + "@" + e.referencePrice().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder("2330@95", "8299@490");
    }

    @Test
    void refetchStartsTenDaysBeforeProgress() {
        store.markFetched("TWSE_DIVIDEND", DATA_DATE.minusDays(1));
        when(client.fetch(eq(Report.DIVIDEND), eq(Exchange.TWSE), any(), any()))
                .thenReturn(List.of(dividend("115/12/15", "2330", "100", "95")));
        sync.syncThrough(DATA_DATE, () -> false);
        org.mockito.Mockito.verify(client).fetch(Report.DIVIDEND, Exchange.TWSE, DATA_DATE.minusDays(11), DATA_DATE);
        assertThat(store.between(DATA_DATE.minusDays(5), DATA_DATE)).hasSize(1);
    }

    @Test
    void sourceFailureKeepsProgress() {
        store.markFetched("TWSE_DIVIDEND", DATA_DATE.minusDays(5));
        when(client.fetch(eq(Report.DIVIDEND), eq(Exchange.TWSE), any(), any()))
                .thenThrow(new SourceException(MarketSource.TWSE_EVENT, SourceException.Kind.FAILED, "x"));
        assertThatThrownBy(() -> sync.syncThrough(DATA_DATE, () -> false)).isInstanceOf(SourceException.class);
        assertThat(store.fetchedThrough("TWSE_DIVIDEND")).contains(DATA_DATE.minusDays(5));
    }

    @Test
    void windowsAreQuartersAndStartTenDaysBack() {
        assertThat(CorporateEventSync.windows(LocalDate.of(2025, 11, 13), DATA_DATE)).hasSize(5)
                .first().satisfies(w -> assertThat(w[1]).isEqualTo(LocalDate.of(2026, 2, 12)));
        assertThat(CorporateEventSync.startFor(DATA_DATE.minusDays(1), DATA_DATE)).isEqualTo(DATA_DATE.minusDays(11));
        assertThat(CorporateEventSync.startFor(null, DATA_DATE)).isEqualTo(DATA_DATE.minusDays(400));
    }
}
