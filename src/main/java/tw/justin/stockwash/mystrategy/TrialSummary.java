package tw.justin.stockwash.mystrategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tw.justin.stockwash.mystrategy.TrialEngine.ExitReason;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeRecord;
import tw.justin.stockwash.mystrategy.TrialEngine.TradeStatus;
import tw.justin.stockwash.screener.Direction;

/** 把試算結果整理成 api.md 的 {@code TrialResult}，包含結論、提醒與警語（BE6）。 */
public final class TrialSummary {

    public static final String BENCHMARK_NAME = "加權股價報酬指數（含股利）";
    public static final String DISCLAIMER = "歷史試算不代表未來績效，也不是投資建議。";
    /** 已賣出少於這個筆數，就提醒結果可能只是運氣。 */
    static final int FEW_TRADES = 30;

    public record Reminder(String code, String message) {
    }

    public record Benchmark(String name, Double finalValue, Double returnPct, Double maxDrawdownPct) {
    }

    public record Skipped(int noTrade, int limitLocked, int noCash) {
    }

    public record Settings(int trialDays, BigDecimal costPct) {
    }

    public record Daily(LocalDate date, double value, Double benchmarkValue) {
    }

    public record Result(LocalDate from, LocalDate to, double finalValue, double returnPct, int closedTrades,
            int openTrades, Double successRate, Double avgNetReturnPct, double maxDrawdownPct, double maxDrawdownAmount,
            Map<ExitReason, Integer> exitCounts, Skipped skipped, Benchmark benchmark, List<Daily> daily,
            String conclusion, List<Reminder> reminders, List<String> notes, Settings settings, String disclaimer) {
    }

    private TrialSummary() {
    }

    public static Result summarize(TrialEngine.Outcome o, TrialSpec spec, BigDecimal costPct) {
        long principal = spec.principal();
        List<TradeRecord> closed = o.trades().stream().filter(t -> t.status() == TradeStatus.CLOSED).toList();
        int open = (int) o.trades().stream().filter(t -> t.status() == TradeStatus.OPEN).count();
        Double successRate = closed.isEmpty() ? null
                : round(closed.stream().filter(t -> t.netReturnPct().signum() > 0).count() * 100.0 / closed.size(), 2);
        Double avgNet = closed.isEmpty() ? null : round(closed.stream()
                .map(TradeRecord::netReturnPct).reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(closed.size()), 6, RoundingMode.HALF_UP).doubleValue(), 4);
        double finalValue = round(o.finalValue(), 2);
        double returnPct = round((o.finalValue() / principal - 1) * 100, 2);

        double peak = principal;
        double ddPct = 0;
        double ddAmount = 0;
        List<Daily> daily = new ArrayList<>();
        for (TrialEngine.DailyValue d : o.daily()) {
            peak = Math.max(peak, d.value());
            ddPct = Math.max(ddPct, (peak - d.value()) / peak * 100);
            ddAmount = Math.max(ddAmount, peak - d.value());
            daily.add(new Daily(d.date(), round(d.value(), 2), d.benchmarkValue() == null ? null
                    : round(d.benchmarkValue(), 2)));
        }
        Benchmark benchmark = benchmark(o.daily(), principal);

        List<Reminder> reminders = new ArrayList<>();
        reminders.add(new Reminder("ONE_YEAR_ONLY", "只試算了過去一年。反覆調整參數，很容易找到剛好適合過去的設定，未來不一定有效。"));
        reminders.add(new Reminder("RAW_INDICATORS",
                "技術指標用未還原的股價，和每日選股相同；股票分割或大幅除權後，指標會失真一段時間。損益已還原除權息。"));
        int bought = closed.size() + open;
        if (bought == 0) {
            reminders.add(new Reminder("NO_TRADES", "這組設定一年內沒有買進任何股票，可以放寬入選分數或條件。"));
        } else if (closed.size() < FEW_TRADES) {
            reminders.add(new Reminder("FEW_TRADES", "已賣出的只有 " + closed.size() + " 筆，成功率和平均報酬可能只是運氣。"));
        }
        if (benchmark.returnPct() != null && returnPct < benchmark.returnPct()) {
            reminders.add(new Reminder("BELOW_MARKET", "同期大盤（含股利）的報酬是 " + pct(benchmark.returnPct())
                    + "，這組設定比較差。"));
        }
        if (spec.directions().contains(Direction.SHORT)) {
            reminders.add(new Reminder("SHORT_SELLING", "偏空需要融券或借券，實際上可能借不到券、要付借券費，也可能被強制回補。"));
        }
        if (open > 0) {
            reminders.add(new Reminder("OPEN_POSITIONS", "期末還有 " + open + " 檔沒有賣出，用最後一天的收盤價計入金額，不計入成功率。"));
        }

        List<String> notes = List.of(
                "每天只用當晚已公布的資料選股，隔天開盤買進；只有日線，同一天碰到停利和停損時算停損。",
                "成本 " + costPct.stripTrailingZeros().toPlainString() + "%（手續費與交易稅）在買進時一次扣除。",
                "成功率是扣除成本後賺錢的比例，和「策略」頁「碰到目標」的定義不同。",
                "基本面與總經沒有當時的歷史資料，分數一律當作 0。");
        return new Result(o.from(), o.to(), finalValue, returnPct, closed.size(), open, successRate, avgNet,
                round(ddPct, 2), round(ddAmount, 2), o.exitCounts(),
                new Skipped(o.noTrade(), o.limitLocked(), o.noCash()), benchmark, daily,
                conclusion(principal, finalValue, returnPct, bought, benchmark), reminders, notes,
                new Settings(o.daily().size() - 1, costPct.stripTrailingZeros()), DISCLAIMER);
    }

    private static Benchmark benchmark(List<TrialEngine.DailyValue> daily, long principal) {
        Double last = null;
        double peak = principal;
        double dd = 0;
        for (TrialEngine.DailyValue d : daily) {
            if (d.benchmarkValue() == null) {
                continue;
            }
            last = d.benchmarkValue();
            peak = Math.max(peak, last);
            dd = Math.max(dd, (peak - last) / peak * 100);
        }
        if (last == null) {
            return new Benchmark(BENCHMARK_NAME, null, null, null);
        }
        return new Benchmark(BENCHMARK_NAME, round(last, 2), round((last / principal - 1) * 100, 2), round(dd, 2));
    }

    /** 一句白話結論，虧損照實寫。 */
    static String conclusion(long principal, double finalValue, double returnPct, int bought, Benchmark benchmark) {
        if (bought == 0) {
            return "這組設定過去一年沒有買進任何股票，" + money(principal) + "維持不變。";
        }
        String result = returnPct >= 0 ? "賺了 " + pct(returnPct) : "虧損 " + pct(-returnPct);
        String sentence = "投入 " + money(principal) + "，一年後變成 " + money(finalValue) + "，" + result;
        if (benchmark.returnPct() != null) {
            double diff = round(returnPct - benchmark.returnPct(), 2);
            sentence += diff >= 0 ? "，比大盤多 " + points(diff) : "，比大盤少 " + points(-diff);
        }
        return sentence + "。";
    }

    private static String money(double value) {
        return new DecimalFormat("#,##0").format(Math.round(value)) + " 元";
    }

    private static String pct(double value) {
        return new DecimalFormat("0.##").format(value) + "%";
    }

    private static String points(double value) {
        return new DecimalFormat("0.##").format(value) + " 個百分點";
    }

    private static double round(double value, int scale) {
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).doubleValue();
    }
}
