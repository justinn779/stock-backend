package tw.justin.stockwash.mystrategy;

import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 證交所、櫃買中心的民國日期。各表格式不同：{@code 114年03月18日}、{@code 114/06/23}、{@code 1140811}，
 * 也接受西元 {@code 2025-06-18}、{@code 20250618}。
 */
final class RocDates {

    private static final Pattern SEPARATED = Pattern.compile("(\\d{2,4})\\s*[年/\\-.]\\s*(\\d{1,2})\\s*[月/\\-.]\\s*(\\d{1,2})\\s*日?");
    private static final Pattern COMPACT = Pattern.compile("(\\d{2,4})(\\d{2})(\\d{2})");

    private RocDates() {
    }

    /** @throws IllegalArgumentException 不是認得的格式 */
    static LocalDate parse(String text) {
        String s = text == null ? "" : text.strip();
        Matcher m = SEPARATED.matcher(s);
        if (!m.matches()) {
            m = COMPACT.matcher(s);
            if (!m.matches()) {
                throw new IllegalArgumentException("看不懂的日期：" + text);
            }
        }
        int year = Integer.parseInt(m.group(1));
        if (year < 1000) {
            year += 1911;
        }
        return LocalDate.of(year, Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
    }
}
