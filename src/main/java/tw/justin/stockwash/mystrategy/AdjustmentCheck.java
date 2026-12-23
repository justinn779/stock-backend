package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 還原後單日漲跌仍超過 {@value #LIMIT_PCT}% 的檢查（back.md BE1）。台股漲跌停是 10%，超過代表可能漏抓事件或參考價取錯。
 * 只比較連續兩個快照日都有成交的股票，所以剛上市（前一天沒有資料）不會列入。只記警告，不影響試算。
 */
public final class AdjustmentCheck {

    static final double LIMIT_PCT = 11;

    public record Suspect(String code, LocalDate date, double movePct) {
    }

    private AdjustmentCheck() {
    }

    public static List<Suspect> check(TrialDays days, AdjustmentFactors factors) {
        List<Suspect> suspects = new ArrayList<>();
        Map<String, BigDecimal> previous = new HashMap<>();
        for (int i = 0; i < days.size(); i++) {
            DailySnapshot day = days.get(i);
            Map<String, BigDecimal> closes = new HashMap<>();
            for (DailySnapshot.Bar bar : day.bars()) {
                if (!bar.traded()) {
                    continue;
                }
                closes.put(bar.code(), bar.close());
                BigDecimal prev = previous.get(bar.code());
                if (prev == null || prev.signum() <= 0) {
                    continue;
                }
                double adjustedPrev = factors.adjustedPrevClose(bar.code(), day.date(), prev.doubleValue());
                double move = (bar.close().doubleValue() / adjustedPrev - 1) * 100;
                if (Math.abs(move) > LIMIT_PCT) {
                    suspects.add(new Suspect(bar.code(), day.date(), Math.round(move * 100) / 100.0));
                }
            }
            previous = closes;
        }
        return suspects;
    }
}
