package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import tw.justin.stockwash.scoring.StrategyParams;
import tw.justin.stockwash.screener.Direction;
import tw.justin.stockwash.screener.SignalSelector;

/** 用一組參數在一段期間選股，並計算成效。 */
final class Backtester {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    /** 加權平均的中間值多留一些位數，最後才四捨五入到 16 位。 */
    private static final int WORK_SCALE = 30;

    record Result(BacktestStats stats, List<Trade> trades) {
    }

    private record Scored(Observation observation, BigDecimal shortScore) implements SignalSelector.Ranked {
        @Override
        public String code() {
            return observation.code;
        }

        @Override
        public BigDecimal midScore() {
            return observation.midScore();
        }

        @Override
        public BigDecimal institutionalRatio() {
            return observation.institutionalRatio();
        }
    }

    private Backtester() {
    }

    static Result run(BacktestData data, StrategyParams params, BacktestCalendar.Period period) {
        BacktestCalendar calendar = data.calendar;
        BigDecimal[] scores = new BigDecimal[256];
        List<Trade> trades = new ArrayList<>();
        BigDecimal controlSuccess = BigDecimal.ZERO;
        BigDecimal controlReturn = BigDecimal.ZERO;
        int controlSample = 0;
        int weight = 0;
        BigDecimal netSum = BigDecimal.ZERO;
        int[] counts = new int[Trade.Status.values().length];
        BigDecimal value = BigDecimal.ONE;
        BigDecimal peak = BigDecimal.ONE;
        BigDecimal drawdown = BigDecimal.ZERO;

        for (int day = calendar.from(period); day < calendar.to(period); day++) {
            BigDecimal daySum = BigDecimal.ZERO;
            int dayTrades = 0;
            for (Direction direction : Direction.values()) {
                int counted = 0;
                for (Trade trade : select(data, params, scores, day, direction)) {
                    trades.add(trade);
                    counts[trade.result().status().ordinal()]++;
                    if (trade.result().status() != Trade.Status.EXCLUDED) {
                        counted++;
                        daySum = daySum.add(trade.result().netReturnPct());
                    }
                }
                if (counted > 0) {
                    BacktestData.Control control = data.control(day, direction);
                    BigDecimal sample = BigDecimal.valueOf(control.sample);
                    BigDecimal n = BigDecimal.valueOf(counted);
                    controlSuccess = controlSuccess.add(n.multiply(BigDecimal.valueOf(control.success * 100L))
                            .divide(sample, WORK_SCALE, RoundingMode.HALF_UP));
                    controlReturn = controlReturn.add(
                            n.multiply(control.netReturnSum).divide(sample, WORK_SCALE, RoundingMode.HALF_UP));
                    controlSample += control.sample;
                    weight += counted;
                    dayTrades += counted;
                }
            }
            netSum = netSum.add(daySum);
            if (dayTrades > 0) {
                BigDecimal dayReturn = daySum.divide(BigDecimal.valueOf(dayTrades), WORK_SCALE, RoundingMode.HALF_UP);
                value = value.multiply(BigDecimal.ONE.add(dayReturn.movePointLeft(2)), MathContext.DECIMAL128);
                peak = peak.max(value);
                drawdown = drawdown.max(peak.subtract(value).multiply(HUNDRED).divide(peak, MathContext.DECIMAL128));
            }
        }
        return new Result(new BacktestStats(calendar.day(calendar.from(period)),
                calendar.day(calendar.to(period) - 1), calendar.outcomeDay(calendar.to(period) - 1),
                calendar.to(period) - calendar.from(period), counts[Trade.Status.SUCCESS.ordinal()],
                counts[Trade.Status.FAILED.ordinal()], counts[Trade.Status.MISSED.ordinal()],
                counts[Trade.Status.EXCLUDED.ordinal()], average(netSum, weight),
                drawdown.setScale(Trade.SCALE, RoundingMode.HALF_UP), average(controlSuccess, weight),
                average(controlReturn, weight), controlSample), trades);
    }

    private static BigDecimal average(BigDecimal sum, int count) {
        return count == 0 ? null : sum.divide(BigDecimal.valueOf(count), Trade.SCALE, RoundingMode.HALF_UP);
    }

    private static List<Trade> select(BacktestData data, StrategyParams params, BigDecimal[] scores, int day,
            Direction direction) {
        List<Scored> candidates = new ArrayList<>();
        for (Observation o : data.eligible(day)) {
            BigDecimal score = scores[o.signalKey];
            if (score == null) {
                score = o.shortScore(params);
                scores[o.signalKey] = score;
            }
            if (SignalSelector.passes(direction, score, params.entryThreshold())) {
                candidates.add(new Scored(o, score));
            }
        }
        List<Trade> trades = new ArrayList<>();
        for (Scored s : SignalSelector.select(direction, candidates, params.entryThreshold())) {
            Observation o = s.observation();
            trades.add(new Trade(data.calendar.day(day), direction, trades.size() + 1, o.code, s.shortScore(),
                    o.midScore(), o.expectedMovePct(), data.calendar.outcomeDay(day),
                    o.result(direction, data.costPct)));
        }
        return trades;
    }
}
