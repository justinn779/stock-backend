package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.scoring.DimensionScore;
import tw.justin.stockwash.smartorder.TelegramNotifierService;

/** 把清單和前一日結果推播到 Telegram，一個資料日只推一次。 */
@Service
public class ScreenerNotifier {

    static final int MAX_LENGTH = 4096;

    private static final Logger log = LoggerFactory.getLogger(ScreenerNotifier.class);
    private static final Map<String, String> DIMENSION_NAMES = Map.of("TECHNICAL", "技術", "CHIP", "籌碼",
            "FUNDAMENTAL", "基本", "MACRO", "總經");
    /** 成績警示：固定文字，不依回測結果切換。縮短理由時也不會省略。 */
    static final String LOSS_WARNING = "過去一年回測為虧損，僅供觀察";
    /** 理由太長時依序縮短，0 代表不附理由。標的、成績警示和警語不會省略。 */
    private static final int[] REASON_LIMITS = { 200, 80, 40, 20, 0 };

    private final ScreenerStore store;
    private final TelegramNotifierService telegram;

    public ScreenerNotifier(ScreenerStore store, TelegramNotifierService telegram) {
        this.store = store;
        this.telegram = telegram;
    }

    static boolean canSend(String notification) {
        return notification.equals("PENDING") || notification.equals("FAILED");
    }

    /** @param warning 附在訊息最後的系統警告，沒有就是 null */
    public void send(LocalDate dataDate, String warning) {
        if (!store.claimNotification(dataDate)) {
            return; // 已經送過，或正在送
        }
        TelegramNotifierService.Delivery delivery;
        try {
            delivery = telegram.broadcast(message(dataDate, warning));
        } catch (RuntimeException e) {
            store.setNotification(dataDate, "UNCERTAIN");
            throw e;
        }
        store.setNotification(dataDate, delivery.name());
        log.info("{} 的篩選推播：{}", dataDate, delivery);
    }

    private String message(LocalDate dataDate, String warning) {
        ScreenerStore.Day day = store.day(dataDate).orElseThrow();
        List<ScreenerStore.Prediction> today = store.predictions(dataDate);
        LocalDate previousDate = store.previousDay(dataDate).map(ScreenerStore.Day::dataDate).orElse(null);
        List<ScreenerStore.Prediction> previous = previousDate == null ? List.of() : store.predictions(previousDate);
        return compose(day, today, previousDate, previous, warning);
    }

    static String compose(ScreenerStore.Day day, List<ScreenerStore.Prediction> today, LocalDate previousDate,
            List<ScreenerStore.Prediction> previous, String warning) {
        String text = "";
        for (int limit : REASON_LIMITS) {
            text = compose(day, today, previousDate, previous, warning, limit);
            if (text.length() <= MAX_LENGTH) {
                return text;
            }
        }
        return text;
    }

    private static String compose(ScreenerStore.Day day, List<ScreenerStore.Prediction> today, LocalDate previousDate,
            List<ScreenerStore.Prediction> previous, String warning, int reasonLimit) {
        StringBuilder sb = new StringBuilder();
        sb.append("【今日清單】資料日期 ").append(day.dataDate()).append('\n');
        sb.append(LOSS_WARNING).append('\n');
        sb.append("掃描 ").append(day.scannedTwse() + day.scannedTpex()).append(" 檔（上市 ").append(day.scannedTwse())
                .append("、上櫃 ").append(day.scannedTpex()).append("），符合條件 ").append(day.eligibleCount()).append(" 檔\n");
        for (Direction direction : Direction.values()) {
            sb.append('\n').append(label(direction)).append('\n');
            List<ScreenerStore.Prediction> list = today.stream().filter(p -> p.direction() == direction).toList();
            if (list.isEmpty()) {
                sb.append("今日沒有符合條件的標的\n");
            }
            for (ScreenerStore.Prediction p : list) {
                sb.append(p.rank()).append(". ").append(p.code()).append(' ').append(p.name()).append("　收盤 ")
                        .append(plain(p.signalClose())).append("　評分 ").append(signed(p.shortScore()))
                        .append("　目標幅度 ").append(direction.isLong() ? "+" : "-")
                        .append(p.expectedMovePct().setScale(2, RoundingMode.HALF_UP)).append("%\n");
                if (reasonLimit > 0) {
                    sb.append("　").append(shorten(reasons(p.dimensions()), reasonLimit)).append('\n');
                }
            }
        }
        if (previousDate != null) {
            sb.append("\n【前次預測結果】資料日期 ").append(previousDate).append('\n');
            if (previous.isEmpty()) {
                sb.append("當天沒有選出標的\n");
            }
            for (ScreenerStore.Prediction p : previous) {
                sb.append(label(p.direction())).append(' ').append(p.code()).append(' ').append(p.name()).append("：")
                        .append(result(p)).append('\n');
            }
        }
        if (warning != null) {
            sb.append('\n').append(warning).append('\n');
        }
        return sb.append('\n').append(ScreenerTexts.DISCLAIMER).toString();
    }

    private static String result(ScreenerStore.Prediction p) {
        OutcomeJudge.Outcome outcome = p.outcome();
        if (outcome == null) {
            return "等待結果";
        }
        String text = switch (outcome.status()) {
            case SUCCESS -> "成功（" + outcome.targetHitAt() + " 到達目標）";
            case FAILED -> "失敗（" + outcome.stopHitAt() + " 到達停損）";
            case MISSED -> "未達";
            case UNDETERMINED -> switch (outcome.reason()) {
                case NO_TRADE -> "無法判定（當天沒有成交）";
                case MINUTE_DATA_MISSING -> "無法判定（缺分鐘資料）";
                case MINUTE_DATA_MISMATCH -> "無法判定（分鐘資料與日線不符）";
            };
        };
        return outcome.openToClosePct() == null ? text
                : text + "，開盤到收盤 " + signed(outcome.openToClosePct().setScale(2, RoundingMode.HALF_UP)) + "%";
    }

    private static String reasons(List<DimensionScore> dimensions) {
        return dimensions.stream().map(d -> DIMENSION_NAMES.get(d.dimension()) + "：" + d.rationale())
                .collect(Collectors.joining("；"));
    }

    private static String shorten(String text, int limit) {
        return text.length() <= limit ? text : text.substring(0, limit - 1) + "…";
    }

    private static String label(Direction direction) {
        return direction.isLong() ? "▲ 偏多" : "▼ 偏空";
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static String signed(BigDecimal value) {
        return (value.signum() > 0 ? "+" : "") + value.toPlainString();
    }
}
