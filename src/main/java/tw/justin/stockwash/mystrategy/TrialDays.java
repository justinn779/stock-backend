package tw.justin.stockwash.mystrategy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 試算用的一段快照，由舊到新。一年的快照全部解開會超過 100 MB（主機 heap 約 128 MB），
 * 所以平常保留壓縮後的位元組（約 13 MB），試算時一天一天解開。
 */
public interface TrialDays {

    int size();

    LocalDate date(int index);

    DailySnapshot get(int index);

    /** 每檔股票最後一個有成交的位置，判斷下市用。 */
    Map<String, Integer> lastTraded();

    /** 測試用：已經解開的快照。 */
    static TrialDays of(List<DailySnapshot> days) {
        Map<String, Integer> last = new HashMap<>();
        for (int i = 0; i < days.size(); i++) {
            for (DailySnapshot.Bar b : days.get(i).bars()) {
                if (b.traded()) {
                    last.put(b.code(), i);
                }
            }
        }
        Map<String, Integer> lastTraded = Collections.unmodifiableMap(last);
        List<DailySnapshot> copy = List.copyOf(days);
        return new TrialDays() {
            @Override
            public int size() {
                return copy.size();
            }

            @Override
            public LocalDate date(int index) {
                return copy.get(index).date();
            }

            @Override
            public DailySnapshot get(int index) {
                return copy.get(index);
            }

            @Override
            public Map<String, Integer> lastTraded() {
                return lastTraded;
            }
        };
    }

    /** 壓縮後的快照；建立時解開一次算出每檔最後成交的位置，之後每次試算一天一天解開。 */
    static TrialDays compressed(List<byte[]> payloads) {
        List<byte[]> copy = List.copyOf(payloads);
        List<LocalDate> dates = new ArrayList<>(copy.size());
        Map<String, Integer> last = new HashMap<>();
        for (int i = 0; i < copy.size(); i++) {
            DailySnapshot day = DailySnapshot.decode(copy.get(i));
            dates.add(day.date());
            for (DailySnapshot.Bar b : day.bars()) {
                if (b.traded()) {
                    last.put(b.code(), i);
                }
            }
        }
        Map<String, Integer> lastTraded = Collections.unmodifiableMap(last);
        return new TrialDays() {
            @Override
            public int size() {
                return copy.size();
            }

            @Override
            public LocalDate date(int index) {
                return dates.get(index);
            }

            @Override
            public DailySnapshot get(int index) {
                return DailySnapshot.decode(copy.get(index));
            }

            @Override
            public Map<String, Integer> lastTraded() {
                return lastTraded;
            }
        };
    }
}
