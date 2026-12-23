package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import tw.justin.stockwash.scoring.ScoreFormula;
import tw.justin.stockwash.scoring.StrategyParams;

/**
 * 我的策略可用的條件（back.md「可用的條件」）。代號沿用智慧單的 {@code IndicatorKey}，但數值一律用當天收盤資料計算。
 * 融資融券、基本面、總經、大盤、美股不開放。
 */
public enum ConditionKey {
    CHIP_INSTITUTIONAL_NET(Group.CHIP),
    CHIP_FOREIGN_NET(Group.CHIP),
    SCORE_TECHNICAL_SHORT(Group.SCORE),
    SCORE_TECHNICAL_MID(Group.SCORE),
    SCORE_TECHNICAL_LONG(Group.SCORE),
    SCORE_CHIP_SHORT(Group.SCORE),
    SCORE_CHIP_MID(Group.SCORE),
    PRICE_LAST(Group.PRICE),
    PRICE_CHANGE_PCT(Group.PRICE),
    PRICE_VS_MA5(Group.PRICE),
    PRICE_VS_MA10(Group.PRICE),
    PRICE_VS_MA20(Group.PRICE),
    RSI14(Group.TECHNICAL),
    MACD_HIST(Group.TECHNICAL),
    BOLL_UPPER_DIFF(Group.TECHNICAL),
    BOLL_LOWER_DIFF(Group.TECHNICAL),
    VOLUME_RATIO(Group.TECHNICAL);

    public enum Group {
        CHIP, SCORE, PRICE, TECHNICAL
    }

    /** 短期技術評分用標準權重，和評分面板相同，不跟著使用者的權重改變。 */
    private static final StrategyParams STANDARD = StrategyParams.V1;

    private final Group group;

    ConditionKey(Group group) {
        this.group = group;
    }

    public Group group() {
        return group;
    }

    /**
     * @param close         當天收盤價（未還原）
     * @param factorToday   當天的還原係數，沒有事件是 1；漲跌幅用還原後的前一日收盤價
     * @return 沒有資料是 NaN
     */
    public double value(DailySnapshot.Stock s, double close, double factorToday) {
        return switch (this) {
            case CHIP_INSTITUTIONAL_NET -> s.value(SnapshotValue.INSTITUTIONAL_NET);
            case CHIP_FOREIGN_NET -> s.value(SnapshotValue.FOREIGN_NET);
            case SCORE_TECHNICAL_SHORT -> ScoreFormula.round(ScoreFormula.shortTechnical(s.rsi(), s.macd(), s.ma5(),
                    STANDARD)).doubleValue();
            case SCORE_TECHNICAL_MID -> s.value(SnapshotValue.TECHNICAL_MID);
            case SCORE_TECHNICAL_LONG -> s.value(SnapshotValue.TECHNICAL_LONG);
            case SCORE_CHIP_SHORT -> s.chip();
            case SCORE_CHIP_MID -> s.value(SnapshotValue.CHIP_MID);
            case PRICE_LAST -> close;
            case PRICE_CHANGE_PCT -> changePct(close, s.value(SnapshotValue.PREV_CLOSE), factorToday);
            case PRICE_VS_MA5 -> s.value(SnapshotValue.VS_MA5);
            case PRICE_VS_MA10 -> s.value(SnapshotValue.VS_MA10);
            case PRICE_VS_MA20 -> s.value(SnapshotValue.VS_MA20);
            case RSI14 -> s.value(SnapshotValue.RSI14);
            case MACD_HIST -> s.value(SnapshotValue.MACD_HIST);
            case BOLL_UPPER_DIFF -> s.value(SnapshotValue.BOLL_UPPER_DIFF);
            case BOLL_LOWER_DIFF -> s.value(SnapshotValue.BOLL_LOWER_DIFF);
            case VOLUME_RATIO -> s.value(SnapshotValue.VOLUME_RATIO);
        };
    }

    private static double changePct(double close, double prevClose, double factorToday) {
        if (Double.isNaN(prevClose) || prevClose <= 0 || Double.isNaN(close)) {
            return Double.NaN;
        }
        BigDecimal adjustedPrev = BigDecimal.valueOf(prevClose).divide(BigDecimal.valueOf(factorToday), 12,
                RoundingMode.HALF_UP);
        return BigDecimal.valueOf(close).subtract(adjustedPrev).multiply(BigDecimal.valueOf(100))
                .divide(adjustedPrev, 4, RoundingMode.HALF_UP).doubleValue();
    }
}
