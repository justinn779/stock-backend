package tw.justin.stockwash.market;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 解析證交所、櫃買中心的報表 JSON。上櫃行情一天有一萬三千多列（含權證），
 * 所以用串流方式讀取，只留下需要的代號，避免在 512 MB 的主機上一次載入整份文件。
 */
final class ReportParser {

    private static final JsonFactory FACTORY = new JsonFactory();

    record Table(String title, List<String> fields, List<List<String>> rows) {
    }

    record Report(String stat, String date, List<Table> tables) {
    }

    private ReportParser() {
    }

    /**
     * @param keep     第一欄（代號）符合才保留
     * @param everyRow 每一列都會呼叫，包含沒有保留的列（全市場加總用）
     */
    static Report parse(byte[] body, Predicate<String> keep, Consumer<List<String>> everyRow) throws IOException {
        try (JsonParser parser = FACTORY.createParser(body)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IOException("回應不是 JSON 物件");
            }
            String stat = "";
            String date = "";
            List<Table> tables = new ArrayList<>();
            TableBuilder root = new TableBuilder();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String name = parser.currentName();
                JsonToken value = parser.nextToken();
                if (name.equals("stat")) {
                    stat = parser.getText();
                } else if (name.equals("date")) {
                    date = parser.getText();
                } else if (name.equals("tables") && value == JsonToken.START_ARRAY) {
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        TableBuilder table = new TableBuilder();
                        while (parser.nextToken() != JsonToken.END_OBJECT) {
                            String field = parser.currentName();
                            parser.nextToken();
                            table.read(parser, field, keep, everyRow);
                        }
                        tables.add(table.build());
                    }
                } else {
                    root.read(parser, name, keep, everyRow);
                }
            }
            if (!root.fields.isEmpty()) {
                tables.add(root.build());
            }
            return new Report(stat, date, tables);
        }
    }

    private static final class TableBuilder {
        private String title = "";
        private List<String> fields = List.of();
        private final List<List<String>> rows = new ArrayList<>();

        void read(JsonParser parser, String name, Predicate<String> keep, Consumer<List<String>> everyRow)
                throws IOException {
            if (name.equals("title")) {
                title = parser.getText();
            } else if (name.equals("fields") && parser.currentToken() == JsonToken.START_ARRAY) {
                fields = readRow(parser);
            } else if (name.equals("data") && parser.currentToken() == JsonToken.START_ARRAY) {
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    List<String> row = readRow(parser);
                    if (row.isEmpty()) {
                        continue;
                    }
                    everyRow.accept(row);
                    if (keep.test(row.get(0))) {
                        rows.add(row);
                    }
                }
            } else {
                parser.skipChildren();
            }
        }

        private static List<String> readRow(JsonParser parser) throws IOException {
            List<String> cells = new ArrayList<>();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken().isStructStart()) {
                    parser.skipChildren();
                    cells.add("");
                } else {
                    cells.add(parser.currentToken() == JsonToken.VALUE_NULL ? "" : parser.getText().strip());
                }
            }
            return cells;
        }

        Table build() {
            return new Table(title, fields, rows);
        }
    }
}
