package tw.justin.stockwash.mystrategy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 一個交易日的試算資料（BE3）。小數存成固定位數的整數，和 004 的 {@code Observation} 相同，價格 4 位小數。
 * 不存還原係數：載入時才從事件表計算，官方更正後不必重算快照。
 *
 * @param stocks 當天符合資格，或最近 61 個交易日內曾符合的股票（持有中要判斷條件反轉）
 * @param bars   全部股票當天的開高低收
 */
public record DailySnapshot(LocalDate date, List<Stock> stocks, List<Bar> bars) {

    /** 算法或格式改變時加一，舊的快照整批重算。 */
    public static final int FORMAT_VERSION = 1;

    static final int PRICE_SCALE = 4;
    static final int SCORE_SCALE = 4;
    static final int RATIO_SCALE = 10;
    static final int MOVE_SCALE = 12;

    /**
     * @param eligible  當天是否符合每日選股的資格
     * @param rsi       短期子訊號 −1、0、1，和 {@code TechnicalSnapshot} 相同
     * @param chip      短期籌碼分數 −1、0、1
     * @param midScore  中期分數（基本面、總經當作 0）
     * @param values    依 {@link SnapshotValue} 的順序，沒有資料是 NaN
     */
    public record Stock(String code, boolean eligible, int rsi, int macd, int ma5, int chip, BigDecimal midScore,
            BigDecimal institutionalRatio, BigDecimal expectedMovePct, double[] values) {

        public double value(SnapshotValue key) {
            return values[key.ordinal()];
        }
    }

    /** 測試和計算用：全部是 NaN 的數值。 */
    public static double[] noValues() {
        double[] values = new double[SnapshotValue.values().length];
        java.util.Arrays.fill(values, Double.NaN);
        return values;
    }

    /** 沒有成交時四個價格都是 null。 */
    public record Bar(String code, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {
        public boolean traded() {
            return open != null;
        }
    }

    public byte[] encode() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(FORMAT_VERSION);
            out.writeLong(date.toEpochDay());
            out.writeInt(stocks.size());
            out.writeByte(SnapshotValue.values().length);
            for (Stock s : stocks) {
                out.writeUTF(s.code());
                out.writeBoolean(s.eligible());
                out.writeByte(s.rsi());
                out.writeByte(s.macd());
                out.writeByte(s.ma5());
                out.writeByte(s.chip());
                out.writeLong(pack(s.midScore(), SCORE_SCALE));
                out.writeLong(pack(s.institutionalRatio(), RATIO_SCALE));
                out.writeLong(pack(s.expectedMovePct(), MOVE_SCALE));
                for (double v : s.values()) {
                    out.writeDouble(v);
                }
            }
            out.writeInt(bars.size());
            for (Bar b : bars) {
                out.writeUTF(b.code());
                out.writeLong(pack(b.open(), PRICE_SCALE));
                out.writeLong(pack(b.high(), PRICE_SCALE));
                out.writeLong(pack(b.low(), PRICE_SCALE));
                out.writeLong(pack(b.close(), PRICE_SCALE));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /** @throws IllegalStateException 格式版本不同，必須重算 */
    public static DailySnapshot decode(byte[] payload) {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(payload)))) {
            int version = in.readInt();
            if (version != FORMAT_VERSION) {
                throw new IllegalStateException("快照格式版本 " + version + "，目前是 " + FORMAT_VERSION + "，需要重算");
            }
            LocalDate date = LocalDate.ofEpochDay(in.readLong());
            int n = in.readInt();
            int valueCount = in.readByte();
            if (valueCount != SnapshotValue.values().length) {
                throw new IllegalStateException("快照的數值有 " + valueCount + " 種，目前是 " + SnapshotValue.values().length);
            }
            List<Stock> stocks = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                String code = in.readUTF();
                boolean eligible = in.readBoolean();
                int rsi = in.readByte();
                int macd = in.readByte();
                int ma5 = in.readByte();
                int chip = in.readByte();
                BigDecimal mid = unpack(in.readLong(), SCORE_SCALE);
                BigDecimal ratio = unpack(in.readLong(), RATIO_SCALE);
                BigDecimal move = unpack(in.readLong(), MOVE_SCALE);
                double[] values = new double[valueCount];
                for (int k = 0; k < valueCount; k++) {
                    values[k] = in.readDouble();
                }
                stocks.add(new Stock(code, eligible, rsi, macd, ma5, chip, mid, ratio, move, values));
            }
            int m = in.readInt();
            List<Bar> bars = new ArrayList<>(m);
            for (int i = 0; i < m; i++) {
                bars.add(new Bar(in.readUTF(), unpack(in.readLong(), PRICE_SCALE), unpack(in.readLong(), PRICE_SCALE),
                        unpack(in.readLong(), PRICE_SCALE), unpack(in.readLong(), PRICE_SCALE)));
            }
            return new DailySnapshot(date, stocks, bars);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** null 存成 Long.MIN_VALUE。位數不夠時丟出例外，不會默默改變數字。 */
    private static long pack(BigDecimal value, int scale) {
        return value == null ? Long.MIN_VALUE : value.setScale(scale).unscaledValue().longValueExact();
    }

    private static BigDecimal unpack(long value, int scale) {
        return value == Long.MIN_VALUE ? null : BigDecimal.valueOf(value, scale);
    }
}
