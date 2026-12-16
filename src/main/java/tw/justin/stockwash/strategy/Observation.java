package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.util.List;
import tw.justin.stockwash.persistence.ChipMetric;
import tw.justin.stockwash.persistence.PriceHistory;
import tw.justin.stockwash.scoring.ScoreFormula;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.scoring.TechnicalSnapshot;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.screener.PriceMath;

/**
 * 一檔股票在某個選股日的資料，只留選股和判斷結果需要的數字。
 * 一次回測約十幾萬筆，所以把小數存成整數；正式環境的 heap 只有 128 MB。
 */
final class Observation {

    private static final int PRICE_SCALE = 4;
    private static final int RATIO_SCALE = 10;
    private static final int MOVE_SCALE = 12;

    final String code;
    /** 短期子訊號的組合，相同組合的短期分數一定相同。 */
    final int signalKey;
    private final int rsi;
    private final int macd;
    private final int ma5;
    private final int chip;
    private final long midScore;
    private final long institutionalRatio;
    private final long expectedMove;
    /** 下一個交易日的日線，沒有成交時 open 是 -1。 */
    private final long open;
    private final long high;
    private final long low;
    private final long close;

    /**
     * @param prices 到選股日為止的日線，由新到舊
     * @param chips  到選股日為止的籌碼，由新到舊
     * @param next   下一個交易日的日線，沒有成交時是 null
     */
    Observation(String code, TechnicalSnapshot technical, List<PriceHistory> prices, List<ChipMetric> chips,
            long turnover, PriceHistory next) {
        this.code = code;
        this.rsi = technical.rsiSignal();
        this.macd = technical.macdSignal();
        this.ma5 = technical.ma5Signal();
        this.chip = (int) ScoreFormula.shortChip(chips);
        this.signalKey = (rsi + 1) | (macd + 1) << 2 | (ma5 + 1) << 4 | (chip + 1) << 6;
        // 基本面和總經沒有當時的歷史資料，一律當作 0
        this.midScore = pack(ScoreFormula.combine(ScoreFormula.MID,
                ScoreFormula.round(ScoreFormula.midTechnical(technical)),
                ScoreFormula.round(ScoreFormula.midChip(chips)), ScoreFormula.ZERO, ScoreFormula.ZERO), 4);
        Long netShares = chips.isEmpty() ? null : chips.get(0).getInstitutionalNetShares();
        this.institutionalRatio = pack(
                PriceMath.institutionalRatio(netShares, prices.get(0).getClosePrice(), turnover), RATIO_SCALE);
        this.expectedMove = pack(PriceMath.expectedMovePct(prices), MOVE_SCALE);
        boolean traded = next != null && next.getOpenPrice() != null;
        this.open = traded ? pack(next.getOpenPrice(), PRICE_SCALE) : -1;
        this.high = traded ? pack(next.getHighPrice(), PRICE_SCALE) : -1;
        this.low = traded ? pack(next.getLowPrice(), PRICE_SCALE) : -1;
        this.close = traded ? pack(next.getClosePrice(), PRICE_SCALE) : -1;
    }

    /** 位數不夠時會丟出例外，不會默默改變數字。 */
    private static long pack(BigDecimal value, int scale) {
        return value.setScale(scale).unscaledValue().longValueExact();
    }

    BigDecimal shortScore(StrategyParams params) {
        return ScoreFormula.combine(ScoreFormula.shortWeights(params),
                ScoreFormula.round(ScoreFormula.shortTechnical(rsi, macd, ma5, params)),
                ScoreFormula.round(chip), ScoreFormula.ZERO, ScoreFormula.ZERO);
    }

    BigDecimal midScore() {
        return BigDecimal.valueOf(midScore, 4);
    }

    BigDecimal institutionalRatio() {
        return BigDecimal.valueOf(institutionalRatio, RATIO_SCALE);
    }

    BigDecimal expectedMovePct() {
        return BigDecimal.valueOf(expectedMove, MOVE_SCALE);
    }

    Trade.Result result(Direction direction, BigDecimal costPct) {
        return open < 0 ? Trade.Result.EXCLUDED
                : Trade.judge(direction, expectedMovePct(), BigDecimal.valueOf(open, PRICE_SCALE),
                        BigDecimal.valueOf(high, PRICE_SCALE), BigDecimal.valueOf(low, PRICE_SCALE),
                        BigDecimal.valueOf(close, PRICE_SCALE), costPct);
    }
}
