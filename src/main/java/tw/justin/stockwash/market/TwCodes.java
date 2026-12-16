package tw.justin.stockwash.market;

import java.util.regex.Pattern;

/** 台股代號的判斷規則。 */
public final class TwCodes {

    /** 日線表同時存放美股，台股代號一律以數字開頭。H2 與 PostgreSQL 都能執行。 */
    public static final String SQL_IS_TW = "SUBSTRING(code, 1, 1) IN ('0','1','2','3','4','5','6','7','8','9')";

    private static final Pattern COMMON_STOCK = Pattern.compile("(?!91)[1-9]\\d{3}");

    private TwCodes() {
    }

    /**
     * 普通股：1～9 開頭的四位數字，而且不是 91 開頭。
     * 排除 ETF（0 開頭）、權證與特別股（超過四碼）、存託憑證（91 開頭，有四位數也有六位數）。
     */
    public static boolean isCommonStock(String code) {
        return COMMON_STOCK.matcher(code).matches();
    }
}
