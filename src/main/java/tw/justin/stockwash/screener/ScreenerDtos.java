package tw.justin.stockwash.screener;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import tw.justin.stockwash.config.ClockConfig;
import tw.justin.stockwash.market.Exchange;
import tw.justin.stockwash.scoring.DimensionScore;

/** 每日訊號篩選 API 的回應，欄位定義見 stock-spec 的 api.md。 */
public final class ScreenerDtos {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")
            .withZone(ClockConfig.TAIPEI);

    private ScreenerDtos() {
    }

    static String timestamp(Instant instant) {
        return instant == null ? null : TIMESTAMP.format(instant);
    }

    public record ErrorResponse(String code, String message) {
    }

    public record SignalList(LocalDate dataDate, String completedAt, String strategyVersion, int scannedCount,
            Map<String, Integer> scannedByMarket, int eligibleCount, @JsonProperty("long") List<Signal> longs,
            @JsonProperty("short") List<Signal> shorts, LastRun lastRun, String disclaimer) {
    }

    public record LastRun(String status, LocalDate dataDate, String finishedAt) {
    }

    public record Signal(int rank, String code, String name, String market, Exchange exchange, Direction direction,
            BigDecimal close, BigDecimal shortScore, BigDecimal midScore, List<DimensionScore> dimensions,
            BigDecimal expectedMovePct) {

        static Signal from(ScreenerStore.Prediction p) {
            return new Signal(p.rank(), p.code(), p.name(), "TW", p.exchange(), p.direction(), p.signalClose(),
                    p.shortScore(), p.midScore(), p.dimensions(), displayPct(p.expectedMovePct()));
        }
    }

    public record PredictionPage(List<PredictionItem> items, int page, int size, long totalItems, long totalPages) {
    }

    public record PredictionItem(LocalDate dataDate, Direction direction, int rank, String code, String name,
            Exchange exchange, String strategyVersion, BigDecimal signalClose, BigDecimal expectedMovePct,
            String status, String undeterminedReason, LocalDate outcomeDate, BigDecimal open, BigDecimal targetPrice,
            BigDecimal stopPrice, BigDecimal high, BigDecimal low, BigDecimal close, String targetHitAt,
            String stopHitAt, BigDecimal openToClosePct) {

        static PredictionItem from(ScreenerStore.Prediction p) {
            OutcomeJudge.Outcome o = p.outcome();
            OutcomeJudge.DailyBar bar = o == null ? null : o.bar();
            return new PredictionItem(p.dataDate(), p.direction(), p.rank(), p.code(), p.name(), p.exchange(),
                    p.strategyVersion(), p.signalClose(), displayPct(p.expectedMovePct()), p.status(),
                    o == null || o.reason() == null ? null : o.reason().name(), p.outcomeDate(),
                    bar == null ? null : bar.open(), o == null ? null : o.target(), o == null ? null : o.stop(),
                    bar == null ? null : bar.high(), bar == null ? null : bar.low(), bar == null ? null : bar.close(),
                    o == null || o.targetHitAt() == null ? null : o.targetHitAt().toString(),
                    o == null || o.stopHitAt() == null ? null : o.stopHitAt().toString(),
                    o == null ? null : o.openToClosePct());
        }
    }

    public record Performance(Stats summary, List<DailyStats> daily, List<String> strategyVersions,
            String disclaimer) {
    }

    public record DailyStats(LocalDate dataDate, LocalDate outcomeDate, Direction direction, String strategyVersion,
            Stats stats) {
    }

    public record Stats(int success, int failed, int missed, int undetermined, int pending, BigDecimal successRate,
            BigDecimal avgDirectionalChangePct, BigDecimal dailyHitRate, BigDecimal controlHitRate,
            int dailyHitSample, int controlSample) {
    }

    public record RunResponse(long id, LocalDate dataDate, String status, String step, String failedSource,
            String notification, String startedAt, String finishedAt) {
    }

    /** 內部保留 12 位小數計算目標價，對外顯示 6 位。 */
    private static BigDecimal displayPct(BigDecimal value) {
        return value.setScale(6, java.math.RoundingMode.HALF_UP);
    }
}
