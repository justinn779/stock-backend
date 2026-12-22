package tw.justin.stockwash.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** 回應格式都是 2026-12-22 從正式來源取得的。 */
class EventReportClientTest {

    private static byte[] json(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void twseNoDataIsEmpty() {
        assertThat(EventReportClient.parse(MarketSource.TWSE_EVENT, json("{\"stat\":\"很抱歉，沒有符合條件的資料!\"}")))
                .isEmpty();
    }

    @Test
    void tpexNoDataIsAnEmptyTable() {
        var tables = EventReportClient.parse(MarketSource.TPEX_EVENT, json("""
                {"date":"20261219~20261220","tables":[{"title":"","totalCount":0,"fields":["除權息日期","代號","名稱",
                "除權息前收盤價","除權息參考價"],"data":[],"summary":[],"notes":[]}],"stat":"ok"}"""));
        assertThat(tables).singleElement().satisfies(t -> assertThat(t.rows()).isEmpty());
    }

    @Test
    void twseRootTable() {
        var tables = EventReportClient.parse(MarketSource.TWSE_EVENT, json("""
                {"stat":"OK","title":"t","fields":["資料日期","股票代號"],"data":[["115年12月01日","2330"]]}"""));
        assertThat(tables).singleElement().satisfies(t -> assertThat(t.rows()).hasSize(1));
    }

    @Test
    void otherStatusOrGarbageFails() {
        assertThatThrownBy(() -> EventReportClient.parse(MarketSource.TWSE_EVENT, json("{\"stat\":\"系統忙碌\"}")))
                .isInstanceOf(SourceException.class);
        assertThatThrownBy(() -> EventReportClient.parse(MarketSource.TWSE_EVENT, json("<html>")))
                .isInstanceOf(SourceException.class);
        assertThatThrownBy(() -> EventReportClient.parse(MarketSource.TPEX_EVENT, json("{\"stat\":\"ok\",\"tables\":[]}")))
                .isInstanceOf(SourceException.class);
    }
}
