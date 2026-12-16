package tw.justin.stockwash.strategy;

import java.time.LocalDate;
import java.util.List;
import tw.justin.stockwash.scoring.TwScoringInput;

/**
 * 回測的日期安排，全部用交易日計算。選股日依序分成調整期、空一天、驗證期。
 * 空的那一天是調整期最後一天的結果日，所以調整期的任何結果都不會落在驗證期。
 */
final class BacktestCalendar {

    enum Period {
        TUNING, VALIDATION, FULL
    }

    private final List<LocalDate> tradingDays;
    private final int signalDays;
    private final int validationDays;

    /** @param oldestFirst 剛好 settings.requiredDays() 個交易日，由舊到新 */
    BacktestCalendar(List<LocalDate> oldestFirst, TuningSettings settings) {
        if (oldestFirst.size() != settings.requiredDays()) {
            throw new IllegalArgumentException("需要 " + settings.requiredDays() + " 個交易日，實際 " + oldestFirst.size());
        }
        this.tradingDays = List.copyOf(oldestFirst);
        this.signalDays = settings.backtestDays();
        this.validationDays = settings.validationDays();
    }

    int signalDays() {
        return signalDays;
    }

    /** 第 index 個選股日，從 0 開始。index 等於 signalDays() 時是最後一個結果日。 */
    LocalDate day(int index) {
        return tradingDays.get(TwScoringInput.PRICE_ROWS - 1 + index);
    }

    /** 選股日往前算第 count 個交易日，包含當天。 */
    LocalDate windowStart(int index, int count) {
        return tradingDays.get(TwScoringInput.PRICE_ROWS - 1 + index - (count - 1));
    }

    LocalDate outcomeDay(int index) {
        return day(index + 1);
    }

    int from(Period period) {
        return period == Period.VALIDATION ? signalDays - validationDays : 0;
    }

    /** 不含。 */
    int to(Period period) {
        return period == Period.TUNING ? signalDays - validationDays - 1 : signalDays;
    }
}
