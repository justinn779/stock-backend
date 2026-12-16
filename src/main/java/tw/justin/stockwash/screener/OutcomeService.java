package tw.justin.stockwash.screener;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tw.justin.stockwash.market.MarketDataStore;
import tw.justin.stockwash.market.TwDates;
import tw.justin.stockwash.persistence.PriceHistory;

/** 下一個交易日的股價到齊後，判斷每筆預測的結果，並用同一種日線算法計算對照組。 */
@Service
public class OutcomeService {

    private static final Logger log = LoggerFactory.getLogger(OutcomeService.class);
    /** 分鐘線重試的期限：結果日之後再過 5 個交易日。 */
    private static final int MINUTE_RETRY_DAYS = 5;
    private static final int BATCH = 200;

    private final ScreenerStore store;
    private final MarketDataStore marketData;
    private final TwScoringDataLoader dataLoader;
    private final EligibilityService eligibility;
    private final YahooMinuteClient minuteClient;
    private final TransactionTemplate transaction;

    public OutcomeService(ScreenerStore store, MarketDataStore marketData, TwScoringDataLoader dataLoader,
            EligibilityService eligibility, YahooMinuteClient minuteClient, TransactionTemplate transaction) {
        this.store = store;
        this.marketData = marketData;
        this.dataLoader = dataLoader;
        this.eligibility = eligibility;
        this.minuteClient = minuteClient;
        this.transaction = transaction;
    }

    /** 有沒有現在就能處理的結果或對照組。 */
    public boolean hasWork(LocalDate upTo) {
        Set<LocalDate> dates = new HashSet<>();
        store.pendingPredictions().forEach(p -> dates.add(p.dataDate()));
        store.daysWithoutControl().forEach(d -> dates.add(d.dataDate()));
        return dates.stream().anyMatch(date -> nextTradingDay(date, upTo).isPresent());
    }

    /** @param alive 每一步之前呼叫，鎖被別人接手時會丟出例外 */
    public void settle(LocalDate upTo, Runnable alive) {
        Map<LocalDate, List<ScreenerStore.Prediction>> pending = store.pendingPredictions().stream()
                .collect(Collectors.groupingBy(ScreenerStore.Prediction::dataDate));
        pending.forEach((dataDate, predictions) -> nextTradingDay(dataDate, upTo).ifPresent(outcomeDate -> {
            Map<String, PriceHistory> bars = barsOn(outcomeDate,
                    predictions.stream().map(ScreenerStore.Prediction::code).collect(Collectors.toSet()));
            for (ScreenerStore.Prediction prediction : predictions) {
                alive.run();
                decide(prediction, bars.get(prediction.code()), outcomeDate, upTo).ifPresent(
                        outcome -> store.saveOutcome(prediction.id(), outcomeDate, outcome));
            }
        }));
        for (ScreenerStore.Day day : store.daysWithoutControl()) {
            alive.run();
            nextTradingDay(day.dataDate(), upTo).ifPresent(outcomeDate -> saveControls(day, outcomeDate));
        }
    }

    /**
     * 資料日之後第一個有市場股價的日子。中間的平日如果還不知道是不是交易日，就先不判斷。
     */
    private Optional<LocalDate> nextTradingDay(LocalDate dataDate, LocalDate upTo) {
        for (LocalDate date = dataDate.plusDays(1); !date.isAfter(upTo); date = date.plusDays(1)) {
            if (marketData.isTradingDay(date)) {
                return Optional.of(date);
            }
            if (TwDates.isWeekday(date) && !marketData.isNonTradingDay(date)) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private Optional<OutcomeJudge.Outcome> decide(ScreenerStore.Prediction prediction, PriceHistory bar,
            LocalDate outcomeDate, LocalDate upTo) {
        if (bar == null || bar.getOpenPrice() == null) {
            return Optional.of(OutcomeJudge.noTrade());
        }
        OutcomeJudge.DailyBar daily = new OutcomeJudge.DailyBar(bar.getOpenPrice(), bar.getHighPrice(),
                bar.getLowPrice(), bar.getClosePrice());
        Optional<List<OutcomeJudge.MinuteBar>> minutes = minuteClient.fetch(prediction.code(), prediction.exchange(),
                outcomeDate);
        if (minutes.isPresent()) {
            return Optional.of(OutcomeJudge.judge(prediction.direction(), prediction.expectedMovePct(), daily,
                    minutes.get()));
        }
        long daysSince = marketData.tradingDays(upTo, MINUTE_RETRY_DAYS).stream()
                .filter(date -> date.isAfter(outcomeDate)).count();
        if (daysSince >= MINUTE_RETRY_DAYS) {
            return Optional.of(OutcomeJudge.minuteDataMissing(prediction.direction(), prediction.expectedMovePct(),
                    daily));
        }
        return Optional.empty();
    }

    private Map<String, PriceHistory> barsOn(LocalDate date, Set<String> codes) {
        Map<String, PriceHistory> bars = new HashMap<>();
        dataLoader.prices(codes, date, 1).forEach((code, rows) -> {
            if (rows.get(0).getTradeDate().equals(date)) {
                bars.put(code, rows.get(0));
            }
        });
        return bars;
    }

    // ---------------------------------------------------------------- 對照組 ----

    private static final class Tally {
        private int sample;
        private int hit;

        void add(Direction direction, BigDecimal expectedMovePct, PriceHistory bar) {
            if (bar == null || bar.getOpenPrice() == null) {
                return; // 當天沒有成交的不列入
            }
            sample++;
            BigDecimal target = PriceMath.target(direction, bar.getOpenPrice(), expectedMovePct);
            if (PriceMath.hitsTarget(direction, target, bar.getHighPrice(), bar.getLowPrice())) {
                hit++;
            }
        }
    }

    private void saveControls(ScreenerStore.Day day, LocalDate outcomeDate) {
        Map<Direction, Tally> control = Map.of(Direction.LONG, new Tally(), Direction.SHORT, new Tally());
        Map<Direction, Tally> selected = Map.of(Direction.LONG, new Tally(), Direction.SHORT, new Tally());

        List<String> codes = eligibility.scan(day.dataDate()).eligible().stream()
                .map(ScreenerStore.Liquidity::code).toList();
        for (int from = 0; from < codes.size(); from += BATCH) {
            Set<String> part = new HashSet<>(codes.subList(from, Math.min(codes.size(), from + BATCH)));
            Map<String, List<PriceHistory>> history = dataLoader.prices(part, day.dataDate(), 15);
            Map<String, PriceHistory> bars = barsOn(outcomeDate, part);
            history.forEach((code, rows) -> control.forEach(
                    (direction, tally) -> tally.add(direction, PriceMath.expectedMovePct(rows), bars.get(code))));
        }

        List<ScreenerStore.Prediction> predictions = store.predictions(day.dataDate());
        Map<String, PriceHistory> bars = barsOn(outcomeDate,
                predictions.stream().map(ScreenerStore.Prediction::code).collect(Collectors.toSet()));
        predictions.forEach(p -> selected.get(p.direction()).add(p.direction(), p.expectedMovePct(),
                bars.get(p.code())));

        List<ScreenerStore.Control> rows = new ArrayList<>();
        for (Direction direction : Direction.values()) {
            Tally c = control.get(direction);
            Tally s = selected.get(direction);
            rows.add(new ScreenerStore.Control(day.dataDate(), direction, day.strategyVersion(), outcomeDate, c.sample,
                    c.hit, s.sample, s.hit));
        }
        transaction.executeWithoutResult(tx -> rows.forEach(store::saveControl));
        log.info("{} 的對照組完成（結果日 {}，樣本 {} 檔）", day.dataDate(), outcomeDate, rows.get(0).controlSample());
    }
}
