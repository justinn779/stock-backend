package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** 累計成效的算法。一個 Group 是某個資料日、某個方向。 */
final class PerformanceCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** control 為 null 代表下一個交易日的資料還沒到齊。 */
    record Group(List<ScreenerStore.OutcomeRow> predictions, ScreenerStore.Control control) {
    }

    private PerformanceCalculator() {
    }

    /** 單日：對照組直接用當天的比例。 */
    static ScreenerDtos.Stats daily(Group group) {
        ScreenerStore.Control c = group.control();
        return stats(List.of(group), c == null ? null : rate(c.controlHit(), c.controlSample()),
                c == null ? 0 : c.controlSample());
    }

    /**
     * 累計：對照組只計入該方向有選出股票的日子，並用選出股票中結果日有成交的檔數加權，和 dailyHitRate 的樣本一致。
     * 否則選得多和選得少的日子權重不同，兩個比例不能比較。
     */
    static ScreenerDtos.Stats summary(List<Group> groups) {
        BigDecimal weighted = BigDecimal.ZERO;
        int weight = 0;
        int sample = 0;
        for (Group group : groups) {
            ScreenerStore.Control c = group.control();
            if (c == null || c.selectedSample() == 0 || c.controlSample() == 0) {
                continue;
            }
            int selected = c.selectedSample();
            weighted = weighted.add(BigDecimal.valueOf((long) c.controlHit() * selected)
                    .divide(BigDecimal.valueOf(c.controlSample()), 12, RoundingMode.HALF_UP));
            weight += selected;
            sample += c.controlSample();
        }
        BigDecimal controlRate = weight == 0 ? null
                : weighted.multiply(HUNDRED).divide(BigDecimal.valueOf(weight), 4, RoundingMode.HALF_UP);
        return stats(groups, controlRate, sample);
    }

    private static ScreenerDtos.Stats stats(List<Group> groups, BigDecimal controlRate, int controlSample) {
        int success = 0;
        int failed = 0;
        int missed = 0;
        int undetermined = 0;
        int pending = 0;
        int dailyHit = 0;
        int dailySample = 0;
        BigDecimal change = BigDecimal.ZERO;
        for (Group group : groups) {
            for (ScreenerStore.OutcomeRow row : group.predictions()) {
                switch (row.status()) {
                    case "SUCCESS" -> success++;
                    case "FAILED" -> failed++;
                    case "MISSED" -> missed++;
                    case "UNDETERMINED" -> undetermined++;
                    default -> pending++;
                }
                if (!row.status().equals("UNDETERMINED") && !row.status().equals("PENDING")) {
                    // 依預測方向計算：偏空時下跌為正
                    change = row.direction().isLong() ? change.add(row.openToClosePct())
                            : change.subtract(row.openToClosePct());
                }
            }
            if (group.control() != null) {
                dailyHit += group.control().selectedHit();
                dailySample += group.control().selectedSample();
            }
        }
        int decided = success + failed + missed;
        return new ScreenerDtos.Stats(success, failed, missed, undetermined, pending, rate(success, decided),
                decided == 0 ? null : change.divide(BigDecimal.valueOf(decided), 4, RoundingMode.HALF_UP),
                rate(dailyHit, dailySample), controlRate, dailySample, controlSample);
    }

    private static BigDecimal rate(int part, int total) {
        return total == 0 ? null
                : BigDecimal.valueOf(part).multiply(HUNDRED).divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP);
    }
}
