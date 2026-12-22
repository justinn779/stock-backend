package tw.justin.stockwash.smartorder;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Function;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.persistence.SmartOrderRule;
import tw.justin.stockwash.quote.QuoteOrigin;
import tw.justin.stockwash.quote.QuoteView;

/** 條件通知的 Telegram 文字。條件一律寫成中文，不出現指標或運算子的代碼。 */
final class AlertMessage {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private AlertMessage() {
    }

    /**
     * @param stage "EOD" 或 "INTRADAY"
     * @param currentValue 取得條件判斷時的實際值，拿不到回傳 null
     * @param quote 盤中用到報價時的那一份，其他情況是 null
     */
    static String build(SmartOrderRule rule, String stage, List<SmartOrderCondition> conditions,
            Function<SmartOrderCondition, String> currentValue, QuoteView quote) {
        StringBuilder text = new StringBuilder();
        text.append("[條件通知] ").append(rule.getName()).append(" 條件成立\n");
        String market = marketName(rule.getMarket());
        String target = "STOCK".equalsIgnoreCase(rule.getScope()) ? rule.getCode() + "（" + market + "）"
                : market + "大盤／總經";
        text.append("範圍：").append(target).append('\n');
        text.append("階段：").append("EOD".equals(stage) ? "盤後條件" : "盤中條件").append('\n');
        for (SmartOrderCondition condition : conditions) {
            text.append("- ").append(describe(condition, currentValue.apply(condition))).append('\n');
        }
        if (quote != null && quote.tradeTime() != null) {
            text.append("報價時間 ").append(quote.tradeTime().atZone(ClockConfig.TAIPEI).format(TIME)).append('・')
                    .append(sourceName(quote.source())).append('\n');
        }
        return text.toString();
    }

    /** 「價格：目前價 - MA20 小於 0（目前 -12.5）」。不認得的指標或運算子寫「未知條件」。 */
    static String describe(SmartOrderCondition condition, String current) {
        IndicatorKey key;
        Operator operator;
        try {
            key = IndicatorKey.valueOf(condition.indicatorKey());
            operator = Operator.valueOf(condition.operator());
        } catch (RuntimeException e) {
            return "未知條件";
        }
        String text = key.label() + " " + operatorName(operator) + " " + condition.value();
        return current == null ? text : text + "（目前 " + current + "）";
    }

    static String operatorName(Operator operator) {
        return switch (operator) {
            case GTE -> "大於或等於";
            case LTE -> "小於或等於";
            case GT -> "大於";
            case LT -> "小於";
            case EQ -> "等於";
        };
    }

    static String marketName(String market) {
        return "US".equalsIgnoreCase(market) ? "美股" : "台股";
    }

    static String sourceName(QuoteOrigin origin) {
        if (origin == null) {
            return "未知來源";
        }
        return switch (origin) {
            case FUGLE -> "富果";
            case TWSE_MIS -> "證交所";
            case YAHOO -> "Yahoo";
            case ALPACA -> "Alpaca";
            case DAILY_CLOSE -> "日線收盤價";
        };
    }
}
