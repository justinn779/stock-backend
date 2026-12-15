package tw.justin.stockwash.market;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;

/** 用台北時間決定資料日。只看星期，國定假日由來源有沒有資料判斷。 */
public final class TwDates {

    private static final LocalTime DATA_CUTOFF = LocalTime.of(14, 0);
    private static final LocalTime MARKET_OPEN = LocalTime.of(9, 0);

    private TwDates() {
    }

    /** 平日 14:00 以後是今天，之前是上一個平日；週末是週五。 */
    public static LocalDate dataDate(Clock clock) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        return isWeekday(today) && !now.toLocalTime().isBefore(DATA_CUTOFF) ? today : previousWeekday(today);
    }

    /** 已經過了下一個平日的開盤時間，再產生清單就等於看過答案才預測。 */
    public static boolean isExpired(LocalDate dataDate, Clock clock) {
        LocalDate next = dataDate.plusDays(1);
        while (!isWeekday(next)) {
            next = next.plusDays(1);
        }
        return !ZonedDateTime.now(clock).toLocalDateTime().isBefore(next.atTime(MARKET_OPEN));
    }

    public static LocalDate previousWeekday(LocalDate date) {
        LocalDate previous = date.minusDays(1);
        while (!isWeekday(previous)) {
            previous = previous.minusDays(1);
        }
        return previous;
    }

    public static boolean isWeekday(LocalDate date) {
        return date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY;
    }
}
