package tw.justin.stockwash.chip;

import java.time.LocalDate;
import tw.justin.stockwash.persistence.MarketChipSummary;

public record MarketChipSummaryDto(String market, LocalDate tradeDate, Long foreignNetShares, Long trustNetShares,
        Long dealerNetShares, Long institutionalNetShares, Long marginBalanceTotal, Long marginBalanceChangeTotal) {

    public static MarketChipSummaryDto from(MarketChipSummary entity) {
        return new MarketChipSummaryDto(entity.getMarket(), entity.getTradeDate(), entity.getForeignNetShares(),
                entity.getTrustNetShares(), entity.getDealerNetShares(), entity.getInstitutionalNetShares(),
                entity.getMarginBalanceTotal(), entity.getMarginBalanceChangeTotal());
    }
}
