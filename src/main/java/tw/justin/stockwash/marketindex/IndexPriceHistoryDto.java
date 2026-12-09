package tw.justin.stockwash.marketindex;

import java.math.BigDecimal;
import java.time.LocalDate;
import tw.justin.stockwash.persistence.IndexPriceHistory;

public record IndexPriceHistoryDto(String indexCode, LocalDate tradeDate, BigDecimal closePrice,
        BigDecimal changePoints) {

    public static IndexPriceHistoryDto from(IndexPriceHistory entity) {
        return new IndexPriceHistoryDto(entity.getIndexCode(), entity.getTradeDate(), entity.getClosePrice(),
                entity.getChangePoints());
    }
}
