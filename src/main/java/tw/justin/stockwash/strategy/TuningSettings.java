package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import tw.justin.stockwash.scoring.TwScoringInput;

/** 一次調整實際使用的設定，會和結果一起保存。 */
public record TuningSettings(int backtestDays, int validationDays, int minTuningTrades, int minValidationTrades,
        BigDecimal costPct) {

    /** 資料庫讀出來是 0.5850，去掉多餘的 0 才能比較和顯示。 */
    public TuningSettings {
        costPct = costPct.signum() == 0 ? BigDecimal.ZERO : costPct.stripTrailingZeros();
    }

    /** 第一個選股日的技術指標需要 180 日，最後一個選股日之後還要一天看結果，合計 180 + 選股日數。 */
    public int requiredDays() {
        return TwScoringInput.PRICE_ROWS + backtestDays;
    }
}
