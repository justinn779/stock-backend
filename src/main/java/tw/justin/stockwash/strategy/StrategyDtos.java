package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.screener.ScreenerDtos;

/** 策略 API 的回應，欄位定義見 stock-spec 的 api.md。 */
public final class StrategyDtos {

    private StrategyDtos() {
    }

    public record Overview(String activeVersion, boolean autoUpdateEnabled, List<Version> versions,
            String disclaimer) {
    }

    public record Version(String version, String basedOn, String changeSummary, Params params,
            List<Activation> activations, Backtest backtest, ScreenerDtos.Stats live) {
    }

    public record Activation(String activatedAt, String deactivatedAt, String source, String previousVersion) {
    }

    public record Params(int rsiWeight, int macdWeight, int ma5Weight, BigDecimal technicalWeight,
            BigDecimal chipWeight, BigDecimal entryThreshold) {

        static Params from(StrategyParams p) {
            return new Params(p.rsiWeight(), p.macdWeight(), p.ma5Weight(), p.technicalWeight(), p.chipWeight(),
                    p.entryThreshold());
        }
    }

    public record Backtest(long runId, LocalDate dataDate, Stats full, Stats validation, List<String> notes) {
    }

    public record Stats(LocalDate from, LocalDate to, LocalDate lastOutcomeDate, int signalDays, int trades,
            int success, int failed, int missed, int excluded, BigDecimal successRate, BigDecimal avgNetReturnPct,
            BigDecimal maxDrawdownPct, BigDecimal controlSuccessRate, BigDecimal controlAvgNetReturnPct,
            int controlSample) {

        static Stats from(BacktestStats s) {
            return s == null ? null
                    : new Stats(s.from(), s.to(), s.lastOutcomeDate(), s.signalDays(), s.trades(), s.success(),
                            s.failed(), s.missed(), s.excluded(), round(s.successRate()), round(s.avgNetReturnPct()),
                            round(s.maxDrawdownPct()), round(s.controlSuccessRate()),
                            round(s.controlAvgNetReturnPct()), s.controlSample());
        }
    }

    public record Run(long id, LocalDate dataDate, String status, String step, String decision,
            String adoptedVersion, int candidatesTested, Evaluation current, Evaluation candidate,
            List<Check> checks, Settings settings, List<String> notes, String message, String startedAt,
            String finishedAt) {
    }

    public record Settings(int backtestDays, int validationDays, int minTuningTrades, int minValidationTrades,
            BigDecimal costPct) {

        static Settings from(TuningSettings s) {
            return new Settings(s.backtestDays(), s.validationDays(), s.minTuningTrades(), s.minValidationTrades(),
                    s.costPct());
        }
    }

    public record Evaluation(String version, Params params, String changeSummary, Stats tuning, Stats validation,
            Stats full) {
    }

    public record Check(String code, boolean passed, BigDecimal candidateValue, BigDecimal referenceValue) {

        static Check from(AdoptionRule.Check c) {
            boolean count = c.code() == AdoptionRule.Code.MIN_TRADES;
            return new Check(c.code().name(), c.passed(),
                    count ? integer(c.candidateValue()) : round(c.candidateValue()),
                    count ? integer(c.referenceValue()) : round(c.referenceValue()));
        }

        private static BigDecimal integer(BigDecimal value) {
            return value.setScale(0, RoundingMode.UNNECESSARY);
        }
    }

    public record TradePage(List<TradeItem> items, int page, int size, long totalItems, long totalPages) {
    }

    public record TradeItem(String subject, LocalDate dataDate, Direction direction, int rank, String code,
            BigDecimal shortScore, BigDecimal midScore, BigDecimal expectedMovePct, LocalDate outcomeDate,
            String status, BigDecimal open, BigDecimal targetPrice, BigDecimal stopPrice, BigDecimal high,
            BigDecimal low, BigDecimal close, BigDecimal netReturnPct) {

        static TradeItem from(TuningRunStore.StoredTrade stored) {
            Trade t = stored.trade();
            Trade.Result r = t.result();
            return new TradeItem(stored.subject().name(), t.dataDate(), t.direction(), t.rank(), t.code(),
                    t.shortScore(), t.midScore(), ScreenerDtos.displayPct(t.expectedMovePct()), t.outcomeDate(),
                    r.status().name(), r.open(), r.target(), r.stop(), r.high(), r.low(), r.close(),
                    round(r.netReturnPct()));
        }
    }

    private static BigDecimal round(BigDecimal value) {
        return value == null ? null : value.setScale(4, RoundingMode.HALF_UP);
    }
}
