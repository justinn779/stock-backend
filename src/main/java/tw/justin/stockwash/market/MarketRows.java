package tw.justin.stockwash.market;

import java.math.BigDecimal;

/** 各來源解析後的一列。 */
public final class MarketRows {

    private MarketRows() {
    }

    /** close 為 null 代表當天沒有成交。turnover 是成交金額（元）。 */
    public record Price(String code, String name, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
            Long volume, Long turnover) {
    }

    public record Institutional(String code, long foreign, long trust, long dealer, long total) {
    }

    public record Margin(String code, Long margin, Long marginChange, Long shortSale, Long shortSaleChange) {
    }

    public record Valuation(String code, BigDecimal peRatio, BigDecimal dividendYield, BigDecimal pbRatio) {
    }

    public record Revenue(String code, String yearMonth, Long revenue, BigDecimal momPct, BigDecimal yoyPct) {
    }
}
