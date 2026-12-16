package tw.justin.stockwash.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** 用 2026-12-14 各來源的真實回應（只留幾列）驗證解析。 */
class MarketDataClientTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 14);
    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 13);

    private final MarketHttpClient http = mock(MarketHttpClient.class);
    private final MarketDataClient client = new MarketDataClient(http);

    private static byte[] sample(String name) {
        try (InputStream in = MarketDataClientTest.class.getResourceAsStream("/market/" + name + ".json")) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void respond(String name) {
        respond(sample(name));
    }

    private void respond(byte[] body) {
        when(http.twse(any(), anyString())).thenReturn(body);
        when(http.twseOpenapi(any(), anyString())).thenReturn(body);
        when(http.tpex(any(), anyString())).thenReturn(body);
    }

    private static <T> Map<String, T> byCode(List<T> rows, Function<T, String> code) {
        return rows.stream().collect(Collectors.toMap(code, row -> row));
    }

    @Test
    void twsePrices() {
        respond("twse_price");
        var rows = byCode(client.prices(Exchange.TWSE, DAY, TwCodes::isCommonStock), MarketRows.Price::code);

        assertThat(rows).containsOnlyKeys("1101", "2330", "1435"); // ETF 不保留
        assertThat(rows.get("2330")).isEqualTo(new MarketRows.Price("2330", "台積電", new BigDecimal("2045.00"),
                new BigDecimal("2080.00"), new BigDecimal("2030.00"), new BigDecimal("2050.00"), 29_130_867L,
                59_784_247_686L));
        assertThat(rows.get("1435").close()).as("只有零股成交，成交股數不是 0，但沒有收盤價").isNull();
        assertThat(rows.get("1435").volume()).isEqualTo(403);
    }

    @Test
    void tpexPrices() {
        respond("tpex_price");
        var rows = byCode(client.prices(Exchange.TPEX, DAY, TwCodes::isCommonStock), MarketRows.Price::code);

        assertThat(rows).containsOnlyKeys("6488", "2064"); // 權證不保留
        assertThat(rows.get("6488")).isEqualTo(new MarketRows.Price("6488", "環球晶", new BigDecimal("520.00"),
                new BigDecimal("531.00"), new BigDecimal("489.00"), new BigDecimal("491.00"), 6_552_104L,
                3_300_837_825L));
        assertThat(rows.get("2064").close()).isNull();
    }

    @Test
    void institutional() {
        List<String> everyRow = new ArrayList<>();
        respond("twse_inst");
        var twse = byCode(client.institutional(Exchange.TWSE, DAY, TwCodes::isCommonStock,
                row -> everyRow.add(row.code())), MarketRows.Institutional::code);
        assertThat(twse.get("2330"))
                .isEqualTo(new MarketRows.Institutional("2330", 2_186_035, -232_800, 1_334_540, 3_287_775));
        assertThat(everyRow).as("全市場加總要包含 ETF").contains("0050").hasSizeGreaterThan(twse.size());

        respond("tpex_inst");
        assertThat(byCode(client.institutional(Exchange.TPEX, DAY, TwCodes::isCommonStock, row -> {
        }), MarketRows.Institutional::code).get("6488"))
                .isEqualTo(new MarketRows.Institutional("6488", 1_078_392, -422_000, -191_028, 465_364));
    }

    @Test
    void margin() {
        respond("twse_margin");
        assertThat(byCode(client.margin(Exchange.TWSE, DAY, TwCodes::isCommonStock, row -> {
        }), MarketRows.Margin::code).get("2330")).isEqualTo(new MarketRows.Margin("2330", 27_303L, 5L, 32L, 30L));

        respond("tpex_margin");
        assertThat(byCode(client.margin(Exchange.TPEX, DAY, TwCodes::isCommonStock, row -> {
        }), MarketRows.Margin::code).get("6488")).isEqualTo(new MarketRows.Margin("6488", 7_956L, -80L, 37L, -4L));
    }

    @Test
    void valuations() {
        respond("twse_val");
        assertThat(byCode(client.valuations(Exchange.TWSE, DAY, TwCodes::isCommonStock), MarketRows.Valuation::code)
                .get("2330")).isEqualTo(new MarketRows.Valuation("2330", new BigDecimal("20.87"),
                        new BigDecimal("1.07"), new BigDecimal("7.60")));

        respond("tpex_val");
        assertThat(byCode(client.valuations(Exchange.TPEX, DAY, TwCodes::isCommonStock), MarketRows.Valuation::code)
                .get("6488")).isEqualTo(new MarketRows.Valuation("6488", new BigDecimal("27.65"),
                        new BigDecimal("1.57"), new BigDecimal("1.78")));
    }

    @Test
    void revenues() {
        respond("twse_rev");
        MarketRows.Revenue tsmc = byCode(client.revenues(Exchange.TWSE, TwCodes::isCommonStock),
                MarketRows.Revenue::code).get("2330");
        assertThat(tsmc.yearMonth()).isEqualTo("11511");
        assertThat(tsmc.revenue()).isEqualTo(561_906_541L);
        assertThat(tsmc.yoyPct()).isEqualByComparingTo("63.52851303685409");

        respond("tpex_rev");
        assertThat(client.revenues(Exchange.TPEX, TwCodes::isCommonStock)).extracting(MarketRows.Revenue::code)
                .containsExactly("6488");

        respond("[]".getBytes(StandardCharsets.UTF_8));
        assertKind(() -> client.revenues(Exchange.TWSE, TwCodes::isCommonStock), SourceException.Kind.NO_DATA);
    }

    /** 上市和上櫃「沒有資料」的回應格式不同，都不能當成失敗。 */
    @ParameterizedTest
    @EnumSource(Exchange.class)
    void noDataResponses(Exchange exchange) {
        String prefix = exchange == Exchange.TWSE ? "twse_" : "tpex_";
        respond(prefix + "price_none");
        assertKind(() -> client.prices(exchange, SUNDAY, TwCodes::isCommonStock), SourceException.Kind.NO_DATA);
        respond(prefix + "inst_none");
        assertKind(() -> client.institutional(exchange, SUNDAY, TwCodes::isCommonStock, row -> {
        }), SourceException.Kind.NO_DATA);
        respond(prefix + "margin_none");
        assertKind(() -> client.margin(exchange, SUNDAY, TwCodes::isCommonStock, row -> {
        }), SourceException.Kind.NO_DATA);
        respond(prefix + "val_none");
        assertKind(() -> client.valuations(exchange, SUNDAY, TwCodes::isCommonStock), SourceException.Kind.NO_DATA);
    }

    @Test
    void rejectsOtherDateChangedColumnsAndNonJson() {
        respond("twse_price");
        assertKind(() -> client.prices(Exchange.TWSE, DAY.plusDays(1), TwCodes::isCommonStock),
                SourceException.Kind.FAILED);

        respond(new String(sample("twse_price"), StandardCharsets.UTF_8).replace("\"收盤價\"", "\"成交價\"")
                .getBytes(StandardCharsets.UTF_8));
        assertKind(() -> client.prices(Exchange.TWSE, DAY, TwCodes::isCommonStock), SourceException.Kind.FAILED);

        respond("<html>blocked</html>".getBytes(StandardCharsets.UTF_8));
        assertKind(() -> client.prices(Exchange.TPEX, DAY, TwCodes::isCommonStock), SourceException.Kind.FAILED);
    }

    private static void assertKind(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
            SourceException.Kind kind) {
        assertThatThrownBy(call).isInstanceOfSatisfying(SourceException.class,
                e -> assertThat(e.kind()).isEqualTo(kind));
    }

    @ParameterizedTest
    @CsvSource({ "2330,true", "6488,true", "0050,false", "00679B,false", "2881A,false", "910322,false", "9103,false", "9136,false", "9921,true", "1910,true",
            "030001,false" })
    void commonStockCodes(String code, boolean expected) {
        assertThat(TwCodes.isCommonStock(code)).isEqualTo(expected);
    }
}
