package tw.justin.stockwash.strategy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import tw.justin.stockwash.screener.ScreenerDtos;
import tw.justin.stockwash.screener.ScreenerTexts;

/** 策略的說明與推播文字。 */
final class StrategyTexts {

    private StrategyTexts() {
    }

    /** 回測的限制，網頁直接顯示。 */
    static List<String> notes(BigDecimal costPct) {
        return List.of("回測沒有當時的基本面與總經資料，這兩項一律當作 0，所以回測選出的股票會和當天實際發布的清單不同。各版本與對照組都用相同條件計算，彼此可以比較。",
                "回測只有日線，同一天碰到目標也碰到停損時算失敗；實際成功率用分鐘線判斷先後，兩者的算法不同，不能直接比較。",
                "報酬已扣除來回成本 " + costPct.toPlainString() + "%，但沒有計入滑價，也沒有考慮漲跌停買不到或無法當沖放空的情況。",
                "使用未還原除權息的股價。官方日後更正過的歷史資料，以目前查到的為準。");
    }

    static String adopted(StrategyStore.Version previous, String version, Tuner.Evaluation candidate,
            Tuner.Evaluation current) {
        BacktestStats before = current.validation();
        BacktestStats after = candidate.validation();
        return "【選股策略更換】" + previous.version() + " → " + version + "\n"
                + "調整：" + candidate.changeSummary() + "\n\n"
                + "驗證期 " + after.from() + "～" + after.to() + "（" + previous.version() + " → " + version + "）\n"
                + "回測成功率：" + percent(before.successRate()) + " → " + percent(after.successRate()) + "\n"
                + "扣除成本後平均報酬：" + percent(before.avgNetReturnPct()) + " → " + percent(after.avgNetReturnPct())
                + "\n"
                + "最大回撤：" + percent(before.maxDrawdownPct()) + " → " + percent(after.maxDrawdownPct()) + "\n"
                + "筆數：" + before.trades() + " → " + after.trades() + "\n"
                + "對照組成功率：" + percent(before.controlSuccessRate()) + " → " + percent(after.controlSuccessRate())
                + "\n\n下一份清單開始使用 " + version + "。可以在網頁的「每日選股 → 選股策略」退回，或關閉自動更換。\n\n"
                + ScreenerTexts.DISCLAIMER;
    }

    static String rolledBack(StrategyStore.Version from, StrategyStore.Version to, ScreenerDtos.Stats live) {
        return "【選股策略退回】" + from.version() + " → " + to.version() + "\n"
                + "原因：" + from.version() + " 的實際結果低於對照組\n"
                + "取消的調整：" + from.changeSummary() + "\n\n"
                + "啟用後的實際結果（隔天日線碰到目標的比例）\n"
                + "筆數：" + live.dailyHitSample() + "\n"
                + "選出的股票：" + percent(live.dailyHitRate()) + "\n"
                + "對照組：" + percent(live.controlHitRate()) + "\n\n"
                + "下一份清單開始使用 " + to.version() + "。\n\n" + ScreenerTexts.DISCLAIMER;
    }

    /** 005 改名前存進資料庫的調整說明，讀出時換成新名稱。 */
    static String renameLegacy(String text) {
        return text == null ? null : text.replace("進榜門檻", CandidateGenerator.THRESHOLD_LABEL);
    }

    private static String percent(BigDecimal value) {
        return value == null ? "無" : value.setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }
}
