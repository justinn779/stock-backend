package tw.justin.stockwash.mystrategy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 試算用的一段資料：快照、公司事件、報酬指數。
 * <ul>
 * <li>記憶體有就直接用；沒有就從容器的暫存檔載入；再沒有才從資料庫一次讀完（主機在美國、資料庫在東京）。</li>
 * <li>從資料庫讀到後存一份暫存檔，記憶體釋放後不必重讀資料庫。</li>
 * <li>沒有人使用 10 分鐘，或每日選股開始時，釋放記憶體。</li>
 * <li>公司事件或報酬指數還沒更新到最新的快照日時，試算維持使用前一個資料日。</li>
 * </ul>
 */
@Component
public class TrialData {

    static final Duration IDLE_RELEASE = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(TrialData.class);

    /** 一段試算資料。 */
    public record Window(LocalDate dataDate, TrialDays days, AdjustmentFactors factors,
            Map<LocalDate, BigDecimal> benchmark) {
    }

    private final SnapshotStore snapshots;
    private final CorporateEventStore events;
    private final CorporateEventSync eventSync;
    private final TotalReturnIndexSync index;
    private final MyStrategyProperties properties;
    private final Path cacheDir;
    private volatile Window cached;
    private volatile long lastUsed = System.nanoTime();
    /** 每個資料日只做一次 11% 檢查。 */
    private volatile LocalDate checkedDate;

    public TrialData(SnapshotStore snapshots, CorporateEventStore events, CorporateEventSync eventSync,
            TotalReturnIndexSync index, MyStrategyProperties properties,
            @Value("${stockwash.my-strategy.cache-dir:${java.io.tmpdir}/stockwash-trial}") String cacheDir) {
        this.snapshots = snapshots;
        this.events = events;
        this.eventSync = eventSync;
        this.index = index;
        this.properties = properties;
        this.cacheDir = Path.of(cacheDir);
    }

    /** 試算可以用到哪一天；快照、事件、指數都要到那一天，而且快照要有選股日數 + 1 天。 */
    public Optional<LocalDate> readyDate() {
        Optional<LocalDate> eventsThrough = eventSync.fetchedThroughAll();
        Optional<LocalDate> indexThrough = index.latest();
        if (eventsThrough.isEmpty() || indexThrough.isEmpty()) {
            return Optional.empty();
        }
        LocalDate limit = eventsThrough.get().isBefore(indexThrough.get()) ? eventsThrough.get() : indexThrough.get();
        List<LocalDate> dates = snapshots.latestDates(limit, properties.trialDays() + 1);
        return dates.size() < properties.trialDays() + 1 ? Optional.empty() : Optional.of(dates.get(0));
    }

    public Window load(LocalDate dataDate, BooleanSupplier cancelled) {
        lastUsed = System.nanoTime();
        Window current = cached;
        if (current != null && current.dataDate().equals(dataDate)) {
            return current;
        }
        int count = properties.trialDays() + 1;
        Path file = cacheDir.resolve("window-" + dataDate + "-" + count + "-v" + DailySnapshot.FORMAT_VERSION + ".bin");
        Cached fromFile = readFile(file);
        LocalDate from;
        List<byte[]> payloads;
        if (fromFile != null) {
            from = fromFile.from();
            payloads = fromFile.payloads();
        } else {
            List<LocalDate> dates = snapshots.latestDates(dataDate, count);
            if (dates.size() < count) {
                throw new IllegalStateException("快照不足 " + count + " 天");
            }
            from = dates.get(dates.size() - 1);
            check(cancelled);
            payloads = snapshots.loadPayloads(from, dataDate);
            writeFile(file, from, payloads);
        }
        check(cancelled);
        TrialDays days = TrialDays.compressed(payloads);
        check(cancelled);
        Window window = new Window(dataDate, days, new AdjustmentFactors(events.between(from, dataDate)),
                index.between(from, dataDate));
        if (!dataDate.equals(checkedDate)) {
            checkedDate = dataDate;
            warnSuspects(AdjustmentCheck.check(days, window.factors()));
        }
        cached = window;
        lastUsed = System.nanoTime();
        return window;
    }

    /** 每日選股開始時呼叫。 */
    public void release() {
        cached = null;
    }

    /** 由排程每分鐘呼叫。 */
    public void releaseIfIdle() {
        if (cached != null && System.nanoTime() - lastUsed > IDLE_RELEASE.toNanos()) {
            log.info("試算資料閒置 {} 分鐘，釋放記憶體", IDLE_RELEASE.toMinutes());
            cached = null;
        }
    }

    boolean isCached() {
        return cached != null;
    }

    private static void warnSuspects(List<AdjustmentCheck.Suspect> suspects) {
        if (!suspects.isEmpty()) {
            log.warn("還原後單日漲跌超過 {}% 的有 {} 筆，可能漏抓事件，前幾筆：{}", (int) AdjustmentCheck.LIMIT_PCT,
                    suspects.size(), suspects.subList(0, Math.min(10, suspects.size())));
        }
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("載入試算資料時被要求停止");
        }
    }

    private record Cached(LocalDate from, List<byte[]> payloads) {
    }

    private Cached readFile(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (InputStream raw = Files.newInputStream(file); DataInputStream in = new DataInputStream(raw)) {
            LocalDate from = LocalDate.ofEpochDay(in.readLong());
            int n = in.readInt();
            List<byte[]> payloads = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                byte[] b = new byte[in.readInt()];
                in.readFully(b);
                payloads.add(b);
            }
            log.info("從暫存檔載入試算快照：{} 天、{} 位元組", n, Files.size(file));
            return new Cached(from, payloads);
        } catch (IOException | RuntimeException e) {
            log.warn("暫存檔無法讀取，改讀資料庫：{}", e.toString());
            return null;
        }
    }

    /** 先寫到暫存名稱再改名，寫到一半中斷也不會留下壞檔；同時刪掉舊的。 */
    private void writeFile(Path file, LocalDate from, List<byte[]> payloads) {
        try {
            Files.createDirectories(cacheDir);
            Path tmp = cacheDir.resolve(file.getFileName() + ".tmp");
            try (OutputStream raw = Files.newOutputStream(tmp); DataOutputStream out = new DataOutputStream(raw)) {
                out.writeLong(from.toEpochDay());
                out.writeInt(payloads.size());
                for (byte[] b : payloads) {
                    out.writeInt(b.length);
                    out.write(b);
                }
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            try (DirectoryStream<Path> old = Files.newDirectoryStream(cacheDir, "window-*.bin")) {
                for (Path p : old) {
                    if (!p.equals(file)) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        } catch (IOException e) {
            log.warn("無法寫入試算暫存檔，下次會重讀資料庫：{}", e.toString());
        }
    }
}
