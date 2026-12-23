package tw.justin.stockwash.mystrategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

class DailySnapshotTest {

    static DailySnapshot sample(LocalDate date) {
        return new DailySnapshot(date,
                List.of(new DailySnapshot.Stock("2330", true, 1, 0, -1, 1, new BigDecimal("0.4123"),
                        new BigDecimal("0.0123456789"), new BigDecimal("2.345678901234"), values()),
                        new DailySnapshot.Stock("6488", false, -1, -1, -1, -1, new BigDecimal("-0.5000"), null,
                                new BigDecimal("1.5"), DailySnapshot.noValues())),
                List.of(new DailySnapshot.Bar("2330", new BigDecimal("1050"), new BigDecimal("1060.5"),
                        new BigDecimal("1045"), new BigDecimal("1055.1234")),
                        new DailySnapshot.Bar("1101", null, null, null, null)));
    }

    private static double[] values() {
        double[] v = DailySnapshot.noValues();
        v[SnapshotValue.INSTITUTIONAL_NET.ordinal()] = 123_456_789;
        v[SnapshotValue.RSI14.ordinal()] = 70.0;
        v[SnapshotValue.VS_MA5.ordinal()] = -1.2345;
        return v;
    }

    @Test
    void roundTripsExactly() {
        DailySnapshot original = sample(LocalDate.of(2026, 12, 18));
        DailySnapshot decoded = DailySnapshot.decode(original.encode());
        assertThat(decoded.date()).isEqualTo(original.date());
        assertThat(decoded.stocks()).hasSize(2);
        assertThat(decoded.stocks().get(0).expectedMovePct()).isEqualByComparingTo("2.345678901234");
        assertThat(decoded.stocks().get(0).midScore()).isEqualByComparingTo("0.4123");
        assertThat(decoded.stocks().get(1).institutionalRatio()).isNull();
        assertThat(decoded.stocks().get(1).rsi()).isEqualTo(-1);
        assertThat(decoded.bars().get(0).close()).isEqualByComparingTo("1055.1234");
        assertThat(decoded.bars().get(1).traded()).isFalse();
        assertThat(decoded.stocks().get(0).value(SnapshotValue.INSTITUTIONAL_NET)).isEqualTo(123_456_789);
        assertThat(decoded.stocks().get(0).value(SnapshotValue.RSI14)).isEqualTo(70.0);
        assertThat(decoded.stocks().get(0).value(SnapshotValue.VS_MA5)).isEqualTo(-1.2345);
        assertThat(decoded.stocks().get(0).value(SnapshotValue.CHIP_MID)).isNaN();
    }

    @Test
    void sameInputGivesSameBytes() {
        assertThat(sample(LocalDate.of(2026, 12, 18)).encode()).isEqualTo(sample(LocalDate.of(2026, 12, 18)).encode());
    }

    @Test
    void tooManyDecimalsFailsInsteadOfRounding() {
        DailySnapshot bad = new DailySnapshot(LocalDate.of(2026, 12, 18), List.of(),
                List.of(new DailySnapshot.Bar("2330", new BigDecimal("1.23456"), BigDecimal.ONE, BigDecimal.ONE,
                        BigDecimal.ONE)));
        assertThatThrownBy(bad::encode).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void otherFormatVersionMustBeRebuilt() throws Exception {
        byte[] payload = sample(LocalDate.of(2026, 12, 18)).encode();
        byte[] raw = new GZIPInputStream(new java.io.ByteArrayInputStream(payload)).readAllBytes();
        ByteBuffer.wrap(raw).putInt(0, DailySnapshot.FORMAT_VERSION + 1);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(bytes)) {
            out.write(raw);
        }
        assertThatThrownBy(() -> DailySnapshot.decode(bytes.toByteArray())).isInstanceOf(IllegalStateException.class);
    }
}
