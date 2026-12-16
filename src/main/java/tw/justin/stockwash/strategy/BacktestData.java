package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import tw.justin.stockwash.screener.Direction;

/** 每個選股日符合資格的股票，以及對照組的合計。和策略參數無關，所以各個候選共用。 */
final class BacktestData {

    /** 對照組：某個選股日、某個方向，所有符合資格而且隔天有成交的股票。 */
    static final class Control {
        int sample;
        int success;
        BigDecimal netReturnSum = BigDecimal.ZERO;

        private void add(Trade.Result result) {
            if (result.status() == Trade.Status.EXCLUDED) {
                return;
            }
            sample++;
            if (result.status() == Trade.Status.SUCCESS) {
                success++;
            }
            netReturnSum = netReturnSum.add(result.netReturnPct());
        }
    }

    final BacktestCalendar calendar;
    final BigDecimal costPct;
    private final List<List<Observation>> observations = new ArrayList<>();
    private final List<Map<Direction, Control>> controls = new ArrayList<>();

    BacktestData(BacktestCalendar calendar, BigDecimal costPct) {
        this.calendar = calendar;
        this.costPct = costPct;
        for (int i = 0; i < calendar.signalDays(); i++) {
            observations.add(new ArrayList<>());
            Map<Direction, Control> byDirection = new EnumMap<>(Direction.class);
            for (Direction direction : Direction.values()) {
                byDirection.put(direction, new Control());
            }
            controls.add(byDirection);
        }
    }

    void add(int signalDay, Observation observation) {
        observations.get(signalDay).add(observation);
        controls.get(signalDay).forEach((direction, control) -> control.add(observation.result(direction, costPct)));
    }

    List<Observation> eligible(int signalDay) {
        return observations.get(signalDay);
    }

    Control control(int signalDay, Direction direction) {
        return controls.get(signalDay).get(direction);
    }
}
