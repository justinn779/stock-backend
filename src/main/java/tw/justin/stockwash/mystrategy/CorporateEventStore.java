package tw.justin.stockwash.mystrategy;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tw.justin.stockwash.market.Exchange;

/** 公司事件與抓取進度。一年約三千筆，整批讀寫。 */
@Repository
public class CorporateEventStore {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public CorporateEventStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * 用一段期間抓到的結果取代同一個市場、同一個種類在這段期間的事件，官方更正或撤銷才會反映。
     * @param from 期間開始（含）
     * @param to   期間結束（含）
     */
    @Transactional
    public void replace(Exchange exchange, EventType type, LocalDate from, LocalDate to, List<CorporateEvent> events) {
        jdbc.update("DELETE FROM corporate_event WHERE exchange = ? AND event_type = ? AND event_date BETWEEN ? AND ?",
                exchange.name(), type.name(), from, to);
        Timestamp now = Timestamp.valueOf(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        jdbc.batchUpdate("INSERT INTO corporate_event (code, event_date, event_type, prev_close, reference_price, "
                + "exchange, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)", events.stream()
                        .filter(e -> !e.date().isBefore(from) && !e.date().isAfter(to))
                        .map(e -> new Object[] { e.code(), e.date(), type.name(), e.prevClose(), e.referencePrice(),
                                exchange.name(), now })
                        .distinct().toList());
    }

    public List<CorporateEvent> between(LocalDate from, LocalDate to) {
        return jdbc.query("SELECT code, event_date, event_type, prev_close, reference_price FROM corporate_event "
                + "WHERE event_date BETWEEN ? AND ? ORDER BY event_date, code", (rs, i) -> new CorporateEvent(
                        rs.getString(1), rs.getObject(2, LocalDate.class), EventType.valueOf(rs.getString(3)),
                        rs.getBigDecimal(4), rs.getBigDecimal(5)), from, to);
    }

    public Optional<LocalDate> fetchedThrough(String source) {
        return jdbc.queryForList("SELECT fetched_through FROM corporate_event_progress WHERE source = ?",
                LocalDate.class, source).stream().findFirst();
    }

    public void markFetched(String source, LocalDate through) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        if (jdbc.update("UPDATE corporate_event_progress SET fetched_through = ?, updated_at = ? WHERE source = ?",
                through, now, source) == 0) {
            jdbc.update("INSERT INTO corporate_event_progress (source, fetched_through, updated_at) VALUES (?, ?, ?)",
                    source, through, now);
        }
    }
}
