package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 表頭都是 2026-12-22 從正式來源取得的實際欄位。 */
class EventTableReaderTest {

    @Test
    void twseDividendUsesReferenceNotOpeningBase() {
        List<String> fields = List.of("資料日期", "股票代號", "股票名稱", "除權息前收盤價", "除權息參考價", "權值+息值", "權/息",
                "漲停價格", "跌停價格", "開盤競價基準", "減除股利參考價", "詳細資料", "最近一次申報資料 季別/日期");
        List<List<String>> rows = List.of(
                List.of("115年12月01日", "2330 ", "台積電", "1,050.00", "1,045.00", "5.0", "息", "", "", "1,044.00", "1,045.00", "", ""),
                List.of("115年12月01日", "00939", "ETF", "22.18", "22.03", "0.15", "息", "", "", "22.03", "22.03", "", ""));
        List<CorporateEvent> events = EventTableReader.read(EventType.DIVIDEND, fields, rows,
                EventTableReader.codesFor(EventType.DIVIDEND));
        assertThat(events).containsExactly(new CorporateEvent("2330", LocalDate.of(2026, 12, 1), EventType.DIVIDEND,
                new BigDecimal("1050.00"), new BigDecimal("1045.00")));
    }

    @Test
    void tpexDividend() {
        List<String> fields = List.of("除權息日期", "代號", "名稱", "除權息前收盤價", "除權息參考價", "權值", "息值", "權值+息值",
                "權/息", "漲停價", "跌停價", "開始交易基準價", "減除股利參考價");
        List<CorporateEvent> events = EventTableReader.read(EventType.DIVIDEND, fields,
                List.of(List.of("114/07/01", "8299", "群聯", "500", "490", "", "", "", "", "", "", "489", "490")),
                EventTableReader.codesFor(EventType.DIVIDEND));
        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.date()).isEqualTo(LocalDate.of(2025, 7, 1));
            assertThat(e.referencePrice()).isEqualByComparingTo("490");
        });
    }

    @Test
    void twseReductionUsesResumeReferenceNotExRightReference() {
        List<String> fields = List.of("恢復買賣日期", "股票代號", "名稱", "停止買賣前收盤價格", "恢復買賣參考價", "漲停價格", "跌停價格",
                "開盤競價基準", "除權參考價", "減資原因", "詳細資料");
        List<CorporateEvent> events = EventTableReader.read(EventType.CAPITAL_REDUCTION, fields,
                List.of(List.of("114/06/23", "2371", "大同", "40.15", "41.73", "45.90", "37.60", "41.75", "--", "退還股款", "")),
                EventTableReader.codesFor(EventType.CAPITAL_REDUCTION));
        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.date()).isEqualTo(LocalDate.of(2025, 6, 23));
            assertThat(e.prevClose()).isEqualByComparingTo("40.15");
            assertThat(e.referencePrice()).isEqualByComparingTo("41.73");
        });
    }

    @Test
    void tpexReductionAndParValueHeaders() {
        List<String> reduction = List.of("恢復買賣日期", "股票代號", "名稱", "最後交易日之收盤價格", "減資恢復買賣開始日參考價格", "漲停價格",
                "跌停價格", "開始交易基準價", "除權參考價", "減資原因", "詳細資料");
        assertThat(EventTableReader.read(EventType.CAPITAL_REDUCTION, reduction,
                List.of(List.of("1140811", "8291", "尚茂", "6.82", "25.26", "27.75", "22.75", "25.25", "0.00", "彌補虧損", "")),
                EventTableReader.codesFor(EventType.CAPITAL_REDUCTION)))
                .singleElement().satisfies(e -> assertThat(e.factor()).isCloseTo(6.82 / 25.26, org.assertj.core.data.Offset.offset(1e-12)));
        List<String> parValue = List.of("恢復買賣日期", "證券代號", "證券名稱", "最後交易日之收盤價格", "恢復買賣開始參考價", "漲停價格",
                "跌停價格", "開始交易基準價", "詳細資料");
        assertThat(EventTableReader.read(EventType.PAR_VALUE_CHANGE, parValue,
                List.of(List.of("1140331", "5314", "世紀*           ", "1390.00", "69.50", "76.40", "62.60", "69.50", "")),
                EventTableReader.codesFor(EventType.PAR_VALUE_CHANGE)))
                .singleElement().satisfies(e -> assertThat(e.factor()).isEqualTo(20.0));
    }

    @Test
    void splitKeepsOnly0050() {
        List<String> fields = List.of("恢復買賣日期", "ETF代號", "名稱", "分割(反分割)", "停止買賣前收盤價格", "恢復買賣參考價", "漲停價格",
                "跌停價格", "開盤競價基準");
        List<CorporateEvent> events = EventTableReader.read(EventType.SPLIT, fields, List.of(
                List.of("114/06/11", "00663L", "x", "分割", "170.15", "24.30", "", "", ""),
                List.of("114/06/18", "0050", "元大台灣50", "分割", "188.65", "47.16", "", "", "")),
                EventTableReader.codesFor(EventType.SPLIT));
        assertThat(events).extracting(CorporateEvent::code).containsExactly("0050");
    }

    @Test
    void missingColumnIsAFormatChangeNotNoEvents() {
        assertThatThrownBy(() -> EventTableReader.read(EventType.DIVIDEND, List.of("日期", "代號", "名稱"), List.of(),
                c -> true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void skipsUnparsablePrices() {
        List<String> fields = List.of("資料日期", "股票代號", "名稱", "除權息前收盤價", "除權息參考價");
        assertThat(EventTableReader.read(EventType.DIVIDEND, fields,
                List.of(List.of("114/06/23", "2330", "x", "--", "10")), c -> true)).isEmpty();
    }
}
