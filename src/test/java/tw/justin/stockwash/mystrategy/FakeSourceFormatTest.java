package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import tw.justin.stockwash.market.EventReportClient;
import tw.justin.stockwash.market.MarketSource;

/** QA 假來源（qa/fake-sources/server.py）的事件與報酬指數格式，後端要能照常解析。內容是假來源實際的回應。 */
class FakeSourceFormatTest {

    private static List<CorporateEvent> events(MarketSource source, EventType type, String json) {
        EventReportClient.Table table = EventReportClient.parse(source, json.getBytes(StandardCharsets.UTF_8)).get(0);
        return EventTableReader.read(type, table.fields(), table.rows(), c -> true);
    }

    @Test
    void eventsParse() {
        assertThat(events(MarketSource.TWSE_EVENT, EventType.DIVIDEND, """
                {"stat": "OK", "title": "", "fields": ["資料日期", "股票代號", "股票名稱", "除權息前收盤價", "除權息參考價", "權值+息值", "權/息"], "data": [["115年12月02日", "2330", "台積電", "1,050.00", "1,045.00", "", ""]], "total": 1}""")).singleElement().satisfies(e -> {
            assertThat(e.code()).isEqualTo("2330");
            assertThat(e.date()).isEqualTo(LocalDate.of(2026, 12, 2));
            assertThat(e.prevClose()).isEqualByComparingTo("1050");
            assertThat(e.referencePrice()).isEqualByComparingTo("1045");
        });
        assertThat(events(MarketSource.TPEX_EVENT, EventType.CAPITAL_REDUCTION, """
                {"date": "20261201~20261231", "stat": "ok", "tables": [{"title": "", "totalCount": 1, "fields": ["恢復買賣日期", "股票代號", "名稱", "最後交易日之收盤價格", "減資恢復買賣開始日參考價格"], "data": [["1151203", "5483", "中美晶", "40.15", "41.73"]], "summary": [], "notes": []}]}""")).singleElement()
                .satisfies(e -> assertThat(e.date()).isEqualTo(LocalDate.of(2026, 12, 3)));
        assertThat(events(MarketSource.TPEX_EVENT, EventType.PAR_VALUE_CHANGE, """
                {"date": "20261201~20261231", "stat": "ok", "tables": [{"title": "", "totalCount": 1, "fields": ["恢復買賣日期", "證券代號", "證券名稱", "最後交易日之收盤價格", "恢復買賣開始參考價"], "data": [["1151204", "5483", "中美晶", "1,390.00", "69.50"]], "summary": [], "notes": []}]}""")).singleElement()
                .satisfies(e -> assertThat(e.referencePrice()).isEqualByComparingTo("69.5"));
    }

    @Test
    void totalReturnIndexParses() {
        String json = """
                {"stat": "OK", "date": "20261201", "title": "2026年12月 發行量加權股價報酬指數", "fields": ["日　期", "發行量加權股價報酬指數"], "data": [["115/12/01", "40,000.00"], ["115/12/02", "40,000.00"], ["115/12/03", "40,000.00"], ["115/12/04", "40,000.00"], ["115/12/07", "40,000.00"], ["115/12/08", "40,000.00"], ["115/12/09", "40,000.00"], ["115/12/10", "40,000.00"], ["115/12/11", "40,000.00"], ["115/12/14", "40,000.00"], ["115/12/15", "40,000.00"]]}""";
        var days = TotalReturnIndexSync.read(EventReportClient.parse(MarketSource.TWSE_INDEX_TR,
                json.getBytes(StandardCharsets.UTF_8)).get(0));
        assertThat(days).isNotEmpty();
        assertThat(days.get(0).date()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(days.get(0).close()).isEqualByComparingTo("40000");
    }
}
