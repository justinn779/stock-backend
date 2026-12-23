package tw.justin.stockwash.mystrategy;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 每檔股票的還原係數。持有期間遇到事件，之後的價格乘上累計係數，等於把股利再投入。
 * 技術指標仍用未還原股價，這裡只給損益、停利與停損用。
 */
public final class AdjustmentFactors {

    /** 代號 → 事件日 → 當天的係數（同一天兩種事件已相乘） */
    private final Map<String, TreeMap<LocalDate, Double>> byCode = new HashMap<>();

    public AdjustmentFactors(Collection<CorporateEvent> events) {
        for (CorporateEvent e : events) {
            byCode.computeIfAbsent(e.code(), k -> new TreeMap<>()).merge(e.date(), e.factor(), (a, b) -> a * b);
        }
    }

    /** 某一天的係數，沒有事件是 1。 */
    public double on(String code, LocalDate date) {
        TreeMap<LocalDate, Double> days = byCode.get(code);
        return days == null ? 1.0 : days.getOrDefault(date, 1.0);
    }

    /**
     * 買進後到 {@code date} 的累計係數：事件日在 {@code bought}（不含）之後、{@code date}（含）以前才算。
     * 買進當天的事件已反映在買進價，不調整。
     */
    public double between(String code, LocalDate bought, LocalDate date) {
        TreeMap<LocalDate, Double> days = byCode.get(code);
        if (days == null || !date.isAfter(bought)) {
            return 1.0;
        }
        double f = 1.0;
        for (double d : days.subMap(bought, false, date, true).values()) {
            f *= d;
        }
        return f;
    }

    /**
     * 還原後的前一日收盤價，給 {@code PRICE_CHANGE_PCT} 用，除權息當天才不會顯示成大跌。
     */
    public double adjustedPrevClose(String code, LocalDate date, double prevClose) {
        return prevClose / on(code, date);
    }
}
