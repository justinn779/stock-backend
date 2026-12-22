package tw.justin.stockwash.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.config.ExternalHttpClients;

/**
 * 交易日行事曆：平日扣掉 market_holiday 的全日休市日。休市日放在記憶體，資料表只在啟動和更新後讀取。
 *
 * <p>某一年完全沒有休市日資料時，平日都當交易日並每天警告一次：寧可多檢查（休市日的報價是 CLOSED，不會誤判），不能少檢查。
 */
@Service
public class MarketCalendar {

    private static final Logger log = LoggerFactory.getLogger(MarketCalendar.class);
    /** 往前、往後找交易日的上限，足以跨過最長的連假。 */
    private static final int MAX_SEARCH_DAYS = 30;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final String twHolidayUrl;
    private final RestClient http = ExternalHttpClients.timeoutBuilder().build();
    private final ObjectMapper json = new ObjectMapper();

    private volatile Map<String, Set<LocalDate>> holidays;
    private final Map<String, LocalDate> warnedOn = new HashMap<>();

    @Value("${stockwash.scheduler.enabled:true}")
    private boolean schedulerEnabled;

    public MarketCalendar(JdbcTemplate jdbc, Clock clock,
            @Value("${stockwash.calendar.tw-holiday-url:https://openapi.twse.com.tw/v1/holidaySchedule/holidaySchedule}")
            String twHolidayUrl) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.twHolidayUrl = twHolidayUrl;
    }

    public boolean isTradingDay(String market, LocalDate date) {
        if (isWeekend(date.getDayOfWeek())) {
            return false;
        }
        Set<LocalDate> days = holidays().getOrDefault(normalize(market), Set.of());
        if (days.stream().noneMatch(day -> day.getYear() == date.getYear())) {
            warnMissingYear(normalize(market), date.getYear());
        }
        return !days.contains(date);
    }

    /** 這一天之後（不含）的第一個交易日。 */
    public LocalDate nextTradingDay(String market, LocalDate date) {
        LocalDate day = date.plusDays(1);
        for (int i = 0; i < MAX_SEARCH_DAYS && !isTradingDay(market, day); i++) {
            day = day.plusDays(1);
        }
        return day;
    }

    /** 這一天或之前最近的交易日。 */
    public LocalDate tradingDayOnOrBefore(String market, LocalDate date) {
        LocalDate day = date;
        for (int i = 0; i < MAX_SEARCH_DAYS && !isTradingDay(market, day); i++) {
            day = day.minusDays(1);
        }
        return day;
    }

    public static boolean isWeekend(DayOfWeek day) {
        return day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY;
    }

    // ---------------------------------------------------------------- 更新 ----

    /** 每天從證交所更新台股的休市日。失敗就沿用表裡的資料。 */
    @Scheduled(cron = "0 20 5 * * *", zone = "Asia/Taipei")
    public void refreshJob() {
        if (schedulerEnabled) {
            refreshTw();
        }
    }

    /** @return 新增的休市日數，失敗是 -1 */
    public int refreshTw() {
        try {
            // 用位元組讀取再以 UTF-8 解析，對方沒有標示字元集時中文才不會變成亂碼
            JsonNode rows = json.readTree(http.get().uri(twHolidayUrl).retrieve().body(byte[].class));
            if (!rows.isArray()) {
                throw new IllegalStateException("回應不是陣列");
            }
            int added = 0;
            for (JsonNode row : rows) {
                LocalDate date = rocDate(row.path("Date").asText(""));
                String name = row.path("Name").asText("").trim();
                // 「開始交易日」「最後交易日」是有交易的日子；「市場無交易」才是休市
                if (date == null || isWeekend(date.getDayOfWeek()) || name.contains("交易日")) {
                    continue;
                }
                added += jdbc.update("INSERT INTO market_holiday (market, holiday_date, note) SELECT 'TW', ?, ?"
                        + " WHERE NOT EXISTS (SELECT 1 FROM market_holiday WHERE market = 'TW' AND holiday_date = ?)",
                        date, name.length() > 100 ? name.substring(0, 100) : name, date);
            }
            holidays = null;
            log.info("台股休市日更新完成：證交所列出 {} 天，新增 {} 天", rows.size(), added);
            return added;
        } catch (Exception e) {
            log.warn("台股休市日更新失敗，沿用現有資料：{}", e.getMessage());
            return -1;
        }
    }

    /** 民國年的 1160101。 */
    static LocalDate rocDate(String text) {
        if (!text.matches("\\d{7}")) {
            return null;
        }
        try {
            return LocalDate.of(Integer.parseInt(text.substring(0, 3)) + 1911, Integer.parseInt(text.substring(3, 5)),
                    Integer.parseInt(text.substring(5)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 測試用：重新從資料表讀取。 */
    public void reload() {
        holidays = null;
    }

    private Map<String, Set<LocalDate>> holidays() {
        Map<String, Set<LocalDate>> current = holidays;
        if (current == null) {
            Map<String, Set<LocalDate>> loaded = new HashMap<>();
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT market, holiday_date FROM market_holiday");
            for (Map<String, Object> row : rows) {
                loaded.computeIfAbsent(String.valueOf(row.get("market")), m -> new HashSet<>())
                        .add(((java.sql.Date) row.get("holiday_date")).toLocalDate());
            }
            holidays = current = loaded;
        }
        return current;
    }

    private void warnMissingYear(String market, int year) {
        LocalDate today = clock.instant().atZone(ClockConfig.TAIPEI).toLocalDate();
        synchronized (warnedOn) {
            if (today.equals(warnedOn.get(market + year))) {
                return;
            }
            warnedOn.put(market + year, today);
        }
        log.warn("{} 沒有 {} 年的休市日資料，平日都當作交易日", market, year);
    }

    private static String normalize(String market) {
        return "US".equalsIgnoreCase(market) ? "US" : "TW";
    }
}
