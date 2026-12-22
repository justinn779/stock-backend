package tw.justin.stockwash.schedule;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.config.ClockConfig;

/**
 * 交易時段判斷：台股台北 09:00～13:30，美股紐約 09:30～16:00（夏令、冬令由時區換算），扣掉休市日。
 * 不認得美股提早收盤日。給條件通知的盤中檢查和即時報價使用。
 */
@Service
public class MarketHoursService {

    public static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    /** 這個時間以後抓到的價格才算收盤價。 */
    private static final LocalTime TW_CLOSE_READY = LocalTime.of(13, 35);
    private static final LocalTime US_CLOSE_READY = LocalTime.of(16, 20);

    private final Clock clock;
    private final MarketCalendar calendar;

    public MarketHoursService(Clock clock, MarketCalendar calendar) {
        this.clock = clock;
        this.calendar = calendar;
    }

    public static ZoneId zone(String market) {
        return "US".equalsIgnoreCase(market) ? NEW_YORK : ClockConfig.TAIPEI;
    }

    public boolean isTwMarketOpen() {
        return isOpen("TW", clock.instant().atZone(ClockConfig.TAIPEI), 9 * 60, 13 * 60 + 30);
    }

    public boolean isUsMarketOpen() {
        return isOpen("US", clock.instant().atZone(NEW_YORK), 9 * 60 + 30, 16 * 60);
    }

    public boolean isOpen(String market) {
        return "US".equalsIgnoreCase(market) ? isUsMarketOpen() : isTwMarketOpen();
    }

    public boolean isAnyMarketOpen() {
        return isTwMarketOpen() || isUsMarketOpen();
    }

    /** 當地的今天。 */
    public LocalDate today(String market) {
        return clock.instant().atZone(zone(market)).toLocalDate();
    }

    /** 那一個交易日的收盤價從什麼時候開始可以取得。 */
    public static Instant closeReadyAt(String market, LocalDate date) {
        LocalTime time = "US".equalsIgnoreCase(market) ? US_CLOSE_READY : TW_CLOSE_READY;
        return date.atTime(time).atZone(zone(market)).toInstant();
    }

    /** 最近一個已經可以取得收盤價的交易日。 */
    public LocalDate lastClosedWeekday(String market) {
        LocalDate date = calendar.tradingDayOnOrBefore(market, today(market));
        while (clock.instant().isBefore(closeReadyAt(market, date))) {
            date = calendar.tradingDayOnOrBefore(market, date.minusDays(1));
        }
        return date;
    }

    public boolean isTradingDay(String market, LocalDate date) {
        return calendar.isTradingDay(market, date);
    }

    /** 這一天之後的第一個交易日（當地日期）。 */
    public LocalDate nextTradingDay(String market, LocalDate date) {
        return calendar.nextTradingDay(market, date);
    }

    public LocalDate tradingDayOnOrBefore(String market, LocalDate date) {
        return calendar.tradingDayOnOrBefore(market, date);
    }

    private boolean isOpen(String market, ZonedDateTime now, int openMinute, int closeMinute) {
        int minuteOfDay = now.getHour() * 60 + now.getMinute();
        return calendar.isTradingDay(market, now.toLocalDate()) && minuteOfDay >= openMinute
                && minuteOfDay <= closeMinute;
    }

    public static boolean isWeekend(DayOfWeek day) {
        return MarketCalendar.isWeekend(day);
    }
}
