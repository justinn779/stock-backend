package tw.justin.stockwash.quote;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tw.justin.stockwash.market.TwCodes;
import tw.justin.stockwash.quote.QuoteStore.DailyClose;
import tw.justin.stockwash.schedule.MarketHoursService;

/** 讀取當下才決定要顯示哪個價格、和什麼比較、可不可靠。不連外部來源。 */
@Component
public class QuoteViewer {

    static final Duration STALE_AFTER = Duration.ofMinutes(5);
    static final BigDecimal MISMATCH_PCT = BigDecimal.valueOf(2);

    private final Clock clock;
    private final MarketHoursService hours;

    public QuoteViewer(Clock clock, MarketHoursService hours) {
        this.clock = clock;
        this.hours = hours;
    }

    /**
     * @param live     記憶體裡採用的報價，沒有就是 null
     * @param lastSeen 最近一次成功抓到這一檔的時間，包含來源確認今天還沒有成交
     * @param closes   日線收盤，新到舊
     * @param twDays   台股已確認的日子，只有要用日線當基準時才查詢
     */
    QuoteView view(String market, String code, LiveQuote live, Instant lastSeen, List<DailyClose> closes,
            Supplier<Map<LocalDate, Boolean>> twDays) {
        LocalDate today = hours.today(market);
        List<DailyClose> usable = closes.stream()
                .filter(c -> !c.date().isAfter(today) && isFinal(market, c)).toList();
        DailyClose daily = usable.stream().filter(c -> isPositive(c.close())).findFirst().orElse(null);

        if (live == null || preferDaily(live, daily, today)) {
            if (daily == null) {
                return new QuoteView(market, code, null, null, null, null, null, null, null, lastSeen, null, null,
                        null, QuoteStatus.NO_DATA);
            }
            BigDecimal reference = live != null && live.tradeDate().equals(daily.date()) ? live.reference() : null;
            return build(market, code, daily.close(), daily.date(), null, lastSeen, QuoteOrigin.DAILY_CLOSE, null,
                    null, reference, usable, twDays, status(market, daily.date(), lastSeen, null));
        }
        return build(market, code, live.price(), live.tradeDate(), live.tradeTime(), lastSeen, live.source(),
                live.checkSource(), live.deviationPct(), live.reference(), usable, twDays,
                status(market, live.tradeDate(), lastSeen, live));
    }

    /** 以前交易日的報價，日線比較新，或報價是盤中抓的、不是收盤價，就改用日線。 */
    private static boolean preferDaily(LiveQuote live, DailyClose daily, LocalDate today) {
        if (daily == null || !live.tradeDate().isBefore(today)) {
            return false;
        }
        return daily.date().isAfter(live.tradeDate())
                || daily.date().equals(live.tradeDate()) && !live.isClosePrice();
    }

    /** 美股日線可能是盤中按「更新」時存的，那時還不是收盤價。 */
    private static boolean isFinal(String market, DailyClose close) {
        return !"US".equals(market) || !close.fetchedAt().isBefore(MarketHoursService.closeReadyAt(market,
                close.date()));
    }

    /** @param live 顯示的是日線收盤價時傳 null */
    private QuoteStatus status(String market, LocalDate tradeDate, Instant lastSeen, LiveQuote live) {
        Instant now = clock.instant();
        LocalDate today = hours.today(market);
        boolean open = hours.isOpen(market);
        if (open) {
            if (lastSeen == null || isOlderThanLimit(lastSeen, now)
                    || live != null && tradeDate.equals(today) && missedTrades(live, now)) {
                return QuoteStatus.STALE;
            }
        } else if (live != null && !live.isClosePrice() || closeIsMissing(market, tradeDate, lastSeen)) {
            return QuoteStatus.STALE;
        }
        if (live != null && live.deviationPct() != null && live.deviationPct().compareTo(MISMATCH_PCT) > 0) {
            return QuoteStatus.MISMATCH;
        }
        return !open || tradeDate.isBefore(today) ? QuoteStatus.CLOSED : QuoteStatus.OK;
    }

    /** 成交時間很舊，而且沒有檢查來源可以證明只是沒人交易，或檢查來源已經有更新的成交。 */
    private static boolean missedTrades(LiveQuote live, Instant now) {
        if (!isOlderThanLimit(live.tradeTime(), now)) {
            return false;
        }
        return live.checkTradeTime() == null
                || Duration.between(live.tradeTime(), live.checkTradeTime()).compareTo(STALE_AFTER) >= 0;
    }

    /** 最近一個平日已經收盤，但還沒有那天的價格，收盤後也還沒成功抓過。假日抓過一次就知道沒有新的收盤價。 */
    private boolean closeIsMissing(String market, LocalDate tradeDate, Instant lastSeen) {
        LocalDate expected = hours.lastClosedWeekday(market);
        return tradeDate.isBefore(expected)
                && (lastSeen == null || lastSeen.isBefore(MarketHoursService.closeReadyAt(market, expected)));
    }

    private static boolean isOlderThanLimit(Instant time, Instant now) {
        return Duration.between(time, now).compareTo(STALE_AFTER) > 0;
    }

    private static QuoteView build(String market, String code, BigDecimal price, LocalDate date, Instant tradeTime,
            Instant fetchedAt, QuoteOrigin source, QuoteOrigin checkSource, BigDecimal deviation,
            BigDecimal reference, List<DailyClose> closes, Supplier<Map<LocalDate, Boolean>> twDays,
            QuoteStatus status) {
        ReferenceType type = QuotePicker.typeOf(market);
        BigDecimal base = reference;
        if (base == null) {
            type = ReferenceType.PREVIOUS_CLOSE;
            base = previousClose(market, code, date, closes, twDays);
        }
        BigDecimal change = null;
        BigDecimal changePct = null;
        if (base != null) {
            change = price.subtract(base).setScale(4, RoundingMode.HALF_UP);
            changePct = price.subtract(base).multiply(BigDecimal.valueOf(100)).divide(base, 4, RoundingMode.HALF_UP);
        }
        return new QuoteView(market, code, price, change, changePct, base, base == null ? null : type, date,
                tradeTime, fetchedAt, source, checkSource, deviation, status);
    }

    /** 日線裡早於 date 的最近收盤價。台股中間有沒確認過的平日時，可能漏了一天，回傳 null。 */
    private static BigDecimal previousClose(String market, String code, LocalDate date, List<DailyClose> closes,
            Supplier<Map<LocalDate, Boolean>> twDays) {
        DailyClose previous = closes.stream().filter(c -> c.date().isBefore(date) && isPositive(c.close()))
                .findFirst().orElse(null);
        if (previous == null) {
            return null;
        }
        if ("TW".equals(market)) {
            for (LocalDate day = previous.date().plusDays(1); day.isBefore(date); day = day.plusDays(1)) {
                LocalDate between = day;
                if (MarketHoursService.isWeekend(day.getDayOfWeek())
                        || closes.stream().anyMatch(c -> c.date().equals(between))) {
                    continue; // 有那天的日線但沒有收盤價，就是當天沒有成交
                }
                Boolean trading = twDays.get().get(day);
                // 全市場日線只保證包含普通股，ETF 沒有那天的日線時不能確定是不是漏了
                if (trading == null || trading && !TwCodes.isCommonStock(code)) {
                    return null;
                }
            }
        }
        return previous.close();
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
