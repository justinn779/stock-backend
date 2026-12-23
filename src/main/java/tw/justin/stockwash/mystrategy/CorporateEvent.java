package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;

/** 一筆公司事件。日期是事件生效（以參考價開始交易）的那一天。 */
public record CorporateEvent(String code, LocalDate date, EventType type, BigDecimal prevClose, BigDecimal referencePrice) {

    /** 還原係數 = 前收盤價 ÷ 參考價。事件之後的價格乘上它，才能和事件之前比較。 */
    public double factor() {
        return prevClose.divide(referencePrice, MathContext.DECIMAL64).doubleValue();
    }
}
