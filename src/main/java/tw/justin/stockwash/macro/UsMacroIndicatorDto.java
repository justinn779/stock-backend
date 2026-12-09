package tw.justin.stockwash.macro;

import java.math.BigDecimal;
import tw.justin.stockwash.persistence.UsMacroIndicator;

public record UsMacroIndicatorDto(
        String yearMonth,
        BigDecimal leadingIndex,
        BigDecimal coincidentIndex,
        BigDecimal unemploymentRate) {

    public static UsMacroIndicatorDto from(UsMacroIndicator entity) {
        return new UsMacroIndicatorDto(entity.getYearMonth(), entity.getLeadingIndex(), entity.getCoincidentIndex(),
                entity.getUnemploymentRate());
    }
}
