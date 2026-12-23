package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tw.justin.stockwash.market.TwCodes;

/**
 * 把證交所、櫃買中心的事件表轉成 {@link CorporateEvent}。欄位依標題找，不寫死位置，
 * 因為各表的「前收盤價」「參考價」名稱不同，日後也可能加欄位。
 */
public final class EventTableReader {

    private static final Logger log = LoggerFactory.getLogger(EventTableReader.class);

    private EventTableReader() {
    }

    /**
     * @param fields 表頭
     * @param rows   資料列
     * @param keepCode 要保留的代號，例如普通股；ETF 分割則只留 0050
     * @throws IllegalArgumentException 找不到必要的欄位：這是來源格式改了，不能當成「沒有事件」
     */
    public static List<CorporateEvent> read(EventType type, List<String> fields, List<List<String>> rows,
            Predicate<String> keepCode) {
        int code = column(fields, h -> h.contains("代號"), "代號");
        int date = dateColumn(fields);
        int prevClose = column(fields, h -> h.contains("收盤"), "前收盤價");
        int reference = referenceColumn(fields);
        List<CorporateEvent> events = new ArrayList<>();
        for (List<String> row : rows) {
            if (row.size() <= Math.max(Math.max(code, date), Math.max(prevClose, reference))) {
                continue;
            }
            String c = row.get(code).strip();
            if (!keepCode.test(c)) {
                continue;
            }
            BigDecimal before = number(row.get(prevClose));
            BigDecimal ref = number(row.get(reference));
            if (before == null || ref == null || before.signum() <= 0 || ref.signum() <= 0) {
                log.warn("{} {} 的價格無法解析，略過：前收盤 {}、參考價 {}", type, c, row.get(prevClose), row.get(reference));
                continue;
            }
            events.add(new CorporateEvent(c, RocDates.parse(row.get(date)), type, before, ref));
        }
        return events;
    }

    /** 普通股，加上 ETF 分割要用的 0050。 */
    public static Predicate<String> codesFor(EventType type) {
        return type == EventType.SPLIT ? "0050"::equals : TwCodes::isCommonStock;
    }

    /**
     * 參考價欄位。減資、面額變更、分割用「恢復買賣（開始日）參考價」，證交所的減資表另有「除權參考價」不能用；
     * 除權息用「除權息參考價」。都不用「開盤競價基準」「開始交易基準價」或「減除股利參考價」。
     */
    private static int referenceColumn(List<String> fields) {
        int resume = indexOf(fields, h -> h.contains("參考價") && h.contains("恢復買賣"));
        if (resume >= 0) {
            return resume;
        }
        int exRight = indexOf(fields, h -> h.equals("除權息參考價"));
        if (exRight >= 0) {
            return exRight;
        }
        return column(fields, h -> h.contains("參考價") && !h.contains("減除"), "參考價");
    }

    /** 減資、面額變更有停止與恢復兩個日期，恢復買賣那天才用參考價交易。 */
    private static int dateColumn(List<String> fields) {
        int resume = indexOf(fields, h -> h.contains("恢復買賣") && h.contains("日"));
        if (resume >= 0) {
            return resume;
        }
        return column(fields, h -> h.contains("日期") && !h.contains("停止"), "日期");
    }

    private static int column(List<String> fields, Predicate<String> match, String name) {
        int i = indexOf(fields, match);
        if (i < 0) {
            throw new IllegalArgumentException("事件表找不到「" + name + "」欄位：" + fields);
        }
        return i;
    }

    private static int indexOf(List<String> fields, Predicate<String> match) {
        for (int i = 0; i < fields.size(); i++) {
            if (match.test(fields.get(i).replace(" ", ""))) {
                return i;
            }
        }
        return -1;
    }

    private static BigDecimal number(String text) {
        String s = text == null ? "" : text.replace(",", "").strip();
        if (s.isEmpty() || s.equals("-") || s.equals("--")) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
