package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 還原後單日漲跌仍超過 {@value #LIMIT_PCT}% 的檢查（back.md BE1）。台股漲跌停是 10%，超過代表可能漏抓事件或參考價取錯。
 * 只比較連續兩個快照日都有成交的股票。只記警告，不影響試算。
 *
 * <p>剛上市、上櫃的股票前 {@value #NEW_LISTING_DAYS} 個交易日沒有漲跌幅限制（7801、7843、7872 在 2026-12 的誤報），
 * 所以在這段資料裡第一次出現成交的股票，從那一天起 {@value #NEW_LISTING_DAYS} 個交易日內不檢查。
 * 資料第一天就有成交的股票看不出上市日，照常檢查。
 */
public final class AdjustmentCheck {

    static final double LIMIT_PCT = 11;
    /** 證交所、櫃買中心：新上市、上櫃股票前 5 個交易日無漲跌幅限制。 */
    static final int NEW_LISTING_DAYS = 5;

    public record Suspect(String code, LocalDate date, double movePct) {
    }

    private AdjustmentCheck() {
    }

    public static List<Suspect> check(TrialDays days, AdjustmentFactors factors) {
        List<Suspect> suspects = new ArrayList<>();
        Map<String, BigDecimal> previous = new HashMap<>();
        /** 第一次有成交的快照日（索引）。 */
        Map<String, Integer> firstTraded = new HashMap<>();
        for (int i = 0; i < days.size(); i++) {
            DailySnapshot day = days.get(i);
            int index = i;
            Map<String, BigDecimal> closes = new HashMap<>();
            for (DailySnapshot.Bar bar : day.bars()) {
                if (!bar.traded()) {
                    continue;
                }
                closes.put(bar.code(), bar.close());
                int first = firstTraded.computeIfAbsent(bar.code(), code -> index);
                BigDecimal prev = previous.get(bar.code());
                if (prev == null || prev.signum() <= 0 || (first > 0 && index - first < NEW_LISTING_DAYS)) {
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
