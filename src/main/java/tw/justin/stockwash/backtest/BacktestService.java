package tw.justin.stockwash.backtest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import tw.justin.stockwash.price.PriceHistoryDto;
import tw.justin.stockwash.price.PriceIngestionService;

/**
 * 最陽春的回測引擎：直接重用技術線圖已經算好的 MA5/MA20 序列，用「黃金交叉買進、死亡交叉賣出」
 * 這個單一策略模擬一次完整的進出場序列，算出總報酬率、勝率、最大回撤，並對照買進持有的報酬率。
 * 之後要擴充成多策略/可調參數，介面（code 進、BacktestResultDto 出）不用大改。
 */
@Service
public class BacktestService {

    private static final String STRATEGY_NAME = "MA5_MA20_CROSS";

    private final PriceIngestionService priceIngestionService;

    public BacktestService(PriceIngestionService priceIngestionService) {
        this.priceIngestionService = priceIngestionService;
    }

    public BacktestResultDto run(String code) {
        List<PriceHistoryDto> series = priceIngestionService.history(code);
        List<PriceHistoryDto> usable = series.stream().filter(d -> d.ma20() != null).toList();
        if (usable.size() < 2) {
            return new BacktestResultDto(code, STRATEGY_NAME, series.size(), BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, 0, List.of());
        }

        List<BacktestTrade> trades = new ArrayList<>();
        boolean inPosition = false;
        var entryDate = usable.get(0).tradeDate();
        BigDecimal entryPrice = null;
        double equity = 1.0;
        double peak = 1.0;
        double maxDrawdown = 0.0;
        BigDecimal prevClose = null;

        for (int i = 0; i < usable.size(); i++) {
            PriceHistoryDto bar = usable.get(i);
            BigDecimal close = bar.close();

            if (inPosition && prevClose != null && close != null && prevClose.signum() != 0) {
                equity *= close.doubleValue() / prevClose.doubleValue();
                peak = Math.max(peak, equity);
                maxDrawdown = Math.max(maxDrawdown, (peak - equity) / peak);
            }

            if (i > 0) {
                PriceHistoryDto prev = usable.get(i - 1);
                if (!inPosition && crossUp(prev, bar)) {
                    inPosition = true;
                    entryDate = bar.tradeDate();
                    entryPrice = close;
                } else if (inPosition && crossDown(prev, bar)) {
                    trades.add(new BacktestTrade(entryDate, entryPrice, bar.tradeDate(), close, pctChange(entryPrice, close)));
                    inPosition = false;
                    entryPrice = null;
                }
            }

            prevClose = close;
        }

        if (inPosition) {
            PriceHistoryDto last = usable.get(usable.size() - 1);
            trades.add(new BacktestTrade(entryDate, entryPrice, last.tradeDate(), last.close(),
                    pctChange(entryPrice, last.close())));
        }

        long wins = trades.stream().filter(t -> t.returnPct().signum() > 0).count();
        BigDecimal winRatePct = trades.isEmpty() ? BigDecimal.ZERO
                : BigDecimal.valueOf(wins * 100.0 / trades.size()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalReturnPct = BigDecimal.valueOf((equity - 1.0) * 100.0).setScale(2, RoundingMode.HALF_UP);
        BigDecimal buyHoldReturnPct = pctChange(usable.get(0).close(), usable.get(usable.size() - 1).close());
        BigDecimal maxDrawdownPct = BigDecimal.valueOf(maxDrawdown * 100.0).setScale(2, RoundingMode.HALF_UP);

        return new BacktestResultDto(code, STRATEGY_NAME, series.size(), totalReturnPct, buyHoldReturnPct, winRatePct,
                maxDrawdownPct, trades.size(), trades);
    }

    private boolean crossUp(PriceHistoryDto prev, PriceHistoryDto cur) {
        if (prev.ma5() == null || prev.ma20() == null || cur.ma5() == null || cur.ma20() == null) {
            return false;
        }
        return prev.ma5().compareTo(prev.ma20()) <= 0 && cur.ma5().compareTo(cur.ma20()) > 0;
    }

    private boolean crossDown(PriceHistoryDto prev, PriceHistoryDto cur) {
        if (prev.ma5() == null || prev.ma20() == null || cur.ma5() == null || cur.ma20() == null) {
            return false;
        }
        return prev.ma5().compareTo(prev.ma20()) >= 0 && cur.ma5().compareTo(cur.ma20()) < 0;
    }

    private BigDecimal pctChange(BigDecimal from, BigDecimal to) {
        if (from == null || to == null || from.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return to.subtract(from).divide(from, 6, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
    }
}
