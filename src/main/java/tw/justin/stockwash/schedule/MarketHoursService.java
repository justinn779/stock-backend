package tw.justin.stockwash.schedule;

import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.springframework.stereotype.Service;

/**
 * 簡化版交易時段判斷：只看星期與時間，不接假日行事曆（與前端 marketStatus.ts 的已知簡化一致）。
 * 給智慧單的盤中評估 job 用，決定現在要不要檢查即時條件。
 */
@Service
public class MarketHoursService {

    private static final ZoneId TAIPEI = ZoneId.of("Asia/Taipei");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    public boolean isTwMarketOpen() {
        ZonedDateTime now = ZonedDateTime.now(TAIPEI);
        if (isWeekend(now.getDayOfWeek())) {
            return false;
        }
        int minuteOfDay = now.getHour() * 60 + now.getMinute();
        return minuteOfDay >= 9 * 60 && minuteOfDay <= 13 * 60 + 30;
    }

    public boolean isUsMarketOpen() {
        ZonedDateTime now = ZonedDateTime.now(NEW_YORK);
        if (isWeekend(now.getDayOfWeek())) {
            return false;
        }
        int minuteOfDay = now.getHour() * 60 + now.getMinute();
        return minuteOfDay >= 9 * 60 + 30 && minuteOfDay <= 16 * 60;
    }

    public boolean isAnyMarketOpen() {
        return isTwMarketOpen() || isUsMarketOpen();
    }

    private boolean isWeekend(DayOfWeek day) {
        return day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY;
    }
}
