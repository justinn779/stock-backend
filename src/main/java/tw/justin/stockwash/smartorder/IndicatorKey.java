package tw.justin.stockwash.smartorder;

/**
 * 智慧單條件可用的指標目錄 v1。timing 決定這個指標只能放在隔日條件還是即時條件；
 * scope 決定這個指標是個股層級還是大盤層級；valueType 決定 value 要當數字比還是字串相等比。
 */
public enum IndicatorKey {

    // ---- 個股 EOD ----
    CHIP_INSTITUTIONAL_NET("籌碼：三大法人合計買賣超(股)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    CHIP_FOREIGN_NET("籌碼：外資買賣超(股)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    CHIP_MARGIN_BALANCE("籌碼：融資餘額(股)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    CHIP_MARGIN_BALANCE_CHANGE("籌碼：融資餘額變化(股)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    CHIP_SHORT_BALANCE("籌碼：融券餘額(股)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    US_CHIP_INSIDER_NET("籌碼：近90天內部人淨買賣超(股，僅美股)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    FUND_PE_RATIO("基本面：本益比", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    FUND_DIVIDEND_YIELD("基本面：殖利率%(僅台股)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    FUND_REVENUE_YOY("基本面：營收年增率%", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_TECHNICAL_SHORT("本檔評分：技術面(短期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_TECHNICAL_MID("本檔評分：技術面(中期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_TECHNICAL_LONG("本檔評分：技術面(長期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_CHIP_SHORT("本檔評分：籌碼面(短期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_CHIP_MID("本檔評分：籌碼面(中期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_CHIP_LONG("本檔評分：籌碼面(長期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_FUNDAMENTAL_SHORT("本檔評分：基本面(短期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_FUNDAMENTAL_MID("本檔評分：基本面(中期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_FUNDAMENTAL_LONG("本檔評分：基本面(長期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_MACRO_SHORT("本檔評分：總經面(短期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_MACRO_MID("本檔評分：總經面(中期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),
    SCORE_MACRO_LONG("本檔評分：總經面(長期，-1~1)", Timing.EOD, Scope.STOCK, ValueType.NUMBER),

    // ---- 個股 INTRADAY ----
    PRICE_LAST("價格：目前成交價", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    PRICE_CHANGE_PCT("價格：今日漲跌幅%", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    PRICE_VS_MA5("價格：目前價 - MA5", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    PRICE_VS_MA10("價格：目前價 - MA10", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    PRICE_VS_MA20("價格：目前價 - MA20", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    RSI14("技術：RSI(14)", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    MACD_HIST("技術：MACD 柱狀圖", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    BOLL_UPPER_DIFF("技術：目前價 - 布林上緣", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    BOLL_LOWER_DIFF("技術：目前價 - 布林下緣", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),
    VOLUME_RATIO("量能：當日量/近20日均量", Timing.INTRADAY, Scope.STOCK, ValueType.NUMBER),

    // ---- 大盤 EOD ----
    MACRO_TW_SIGNAL_LIGHT("總經：台灣景氣對策信號燈號", Timing.EOD, Scope.MARKET, ValueType.STRING),
    MACRO_TW_SIGNAL_SCORE("總經：台灣景氣對策信號分數", Timing.EOD, Scope.MARKET, ValueType.NUMBER),
    MACRO_TW_LEADING_INDEX("總經：台灣領先指標", Timing.EOD, Scope.MARKET, ValueType.NUMBER),
    MACRO_US_RATE_SPREAD("總經：美債10Y-3M利差(百分點)", Timing.EOD, Scope.MARKET, ValueType.NUMBER),
    MACRO_US_UNEMPLOYMENT("總經：美國失業率%", Timing.EOD, Scope.MARKET, ValueType.NUMBER),
    MACRO_US_INDUSTRIAL_PRODUCTION("總經：美國工業生產指數", Timing.EOD, Scope.MARKET, ValueType.NUMBER),
    MARKET_CHIP_FOREIGN_NET("籌碼：大盤外資合計買賣超(股，僅台股)", Timing.EOD, Scope.MARKET, ValueType.NUMBER),
    MARKET_CHIP_MARGIN_TOTAL("籌碼：大盤融資餘額合計(股，僅台股)", Timing.EOD, Scope.MARKET, ValueType.NUMBER),

    // ---- 大盤 INTRADAY ----
    INDEX_PRICE_LAST("大盤：加權指數最新值(僅台股)", Timing.INTRADAY, Scope.MARKET, ValueType.NUMBER),
    INDEX_VS_MA_MONTH("大盤：加權指數 - 月線(僅台股)", Timing.INTRADAY, Scope.MARKET, ValueType.NUMBER),
    INDEX_VS_MA_QUARTER("大盤：加權指數 - 季線(僅台股)", Timing.INTRADAY, Scope.MARKET, ValueType.NUMBER),
    INDEX_VS_MA_YEAR("大盤：加權指數 - 年線(僅台股)", Timing.INTRADAY, Scope.MARKET, ValueType.NUMBER),
    INDEX_BIAS_YEAR("大盤：加權指數年線乖離率%(僅台股)", Timing.INTRADAY, Scope.MARKET, ValueType.NUMBER),
    INDEX_VOLATILITY("大盤：近20日已實現波動度年化%(僅台股)", Timing.INTRADAY, Scope.MARKET, ValueType.NUMBER);

    public enum Timing { EOD, INTRADAY }

    public enum Scope { STOCK, MARKET }

    public enum ValueType { NUMBER, STRING }

    private final String label;
    private final Timing timing;
    private final Scope scope;
    private final ValueType valueType;

    IndicatorKey(String label, Timing timing, Scope scope, ValueType valueType) {
        this.label = label;
        this.timing = timing;
        this.scope = scope;
        this.valueType = valueType;
    }

    /** 要用即時報價計算。報價不可靠時，包含這種條件的規則整條不判斷。 */
    public boolean needsQuote() {
        return switch (this) {
            case PRICE_LAST, PRICE_CHANGE_PCT, PRICE_VS_MA5, PRICE_VS_MA10, PRICE_VS_MA20, BOLL_UPPER_DIFF,
                    BOLL_LOWER_DIFF -> true;
            default -> false;
        };
    }

    public String label() {
        return label;
    }

    public Timing timing() {
        return timing;
    }

    public Scope scope() {
        return scope;
    }

    public ValueType valueType() {
        return valueType;
    }
}
