package tw.justin.stockwash.macro;

import java.math.BigDecimal;
import tw.justin.stockwash.persistence.MacroIndicator;

public record MacroIndicatorDto(String yearMonth, BigDecimal leadingIndex, BigDecimal coincidentIndex,
        BigDecimal laggingIndex, Integer signalScore, String signalLight) {

    public static MacroIndicatorDto from(MacroIndicator entity) {
        return new MacroIndicatorDto(entity.getYearMonth(), entity.getLeadingIndex(), entity.getCoincidentIndex(),
                entity.getLaggingIndex(), entity.getSignalScore(), entity.getSignalLight());
    }
}
