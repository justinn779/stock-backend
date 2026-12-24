package tw.justin.stockwash.screener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.support.CronExpression;
import tw.justin.stockwash.screener.ScreenerRunStore.Run;
import tw.justin.stockwash.screener.ScreenerRunStore.Status;
import tw.justin.stockwash.screener.ScreenerSelfScheduler.Outcome;
import tw.justin.stockwash.screener.ScreenerSelfScheduler.Timing;

class ScreenerSelfSchedulerTest {

    private static final ZoneId TAIPEI = ZoneId.of(ScreenerSelfScheduler.ZONE);
    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);

    private final ScreenerRunService runs = mock(ScreenerRunService.class);
    private final ScreenerRunStore store = mock(ScreenerRunStore.class);
    private final MutableClock clock = new MutableClock();
    private final List<Duration> slept = new ArrayList<>();

    private ScreenerSelfScheduler scheduler(boolean enabled) {
        return new ScreenerSelfScheduler(runs, store, clock, enabled, Timing.DEFAULT, d -> {
            slept.add(d);
            clock.now = clock.now.plus(d);
        });
    }

    private static Run run(long id, Status status, String step, String source) {
        return new Run(id, MONDAY, status, step, source, Instant.EPOCH, null);
    }

    private static ScreenerRunService.Trigger trigger(Run run) {
        return new ScreenerRunService.Trigger(run, run.status() == Status.RUNNING);
    }

    // ------------------------------------------------------------ 時間判斷 ----

    /** 依序列出某段時間內所有觸發時刻，以及是不是最後一次機會。 */
    private static List<String> firesBetween(LocalDateTime from, LocalDateTime to) {
        List<String> fires = new ArrayList<>();
        for (String[] c : new String[][] { { ScreenerSelfScheduler.EVENING, "" },
                { ScreenerSelfScheduler.LATE_EVENING, "" }, { ScreenerSelfScheduler.LAST_CHANCE, " LAST" } }) {
            CronExpression cron = CronExpression.parse(c[0]);
            for (LocalDateTime t = cron.next(from); t != null && t.isBefore(to); t = cron.next(t)) {
                fires.add(t + c[1]);
            }
        }
        fires.sort(null);
        return fires;
    }

    @Test
    void firesAtTaipeiEveningAndNextMorningOnWeekdaysOnly() {
        assertThat(firesBetween(MONDAY.atTime(14, 0), MONDAY.plusDays(1).atTime(14, 0))).containsExactly(
                "2026-12-21T22:10", "2026-12-21T22:50", "2026-12-21T23:40", "2026-12-22T06:40 LAST");
        // 週五晚上的最後一次機會在週六早上；週六、週日晚上不觸發，週一早上也沒有（週日不是資料日）
        assertThat(firesBetween(MONDAY.plusDays(4).atTime(14, 0), MONDAY.plusDays(7).atTime(14, 0))).containsExactly(
                "2026-12-25T22:10", "2026-12-25T22:50", "2026-12-25T23:40", "2026-12-26T06:40 LAST");
    }

    @Test
    void cronUsesTaipeiTime() throws Exception {
        for (String name : new String[] { "evening", "lateEvening", "lastChance" }) {
            org.springframework.scheduling.annotation.Scheduled s = ScreenerSelfScheduler.class.getMethod(name)
                    .getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);
            assertThat(s.zone()).isEqualTo("Asia/Taipei");
        }
        assertThat(ScreenerSelfScheduler.class.getMethod("lastChance")
                .getAnnotation(org.springframework.scheduling.annotation.Scheduled.class).cron())
                .isEqualTo(ScreenerSelfScheduler.LAST_CHANCE);
    }

    // ------------------------------------------------------------ 追蹤結果 ----

    @Test
    void followsUntilPublished() {
        when(runs.trigger()).thenReturn(trigger(run(7, Status.RUNNING, "抓資料", null)));
        when(store.find(7)).thenReturn(Optional.of(run(7, Status.RUNNING, "算分數", null)),
                Optional.of(run(7, Status.COMPLETED, "完成", null)));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.SETTLED);
        assertThat(slept).containsExactly(Duration.ofMinutes(1), Duration.ofMinutes(1));
        verify(runs, times(1)).trigger();
    }

    @Test
    void reusesTheRunAlreadyStartedByGithub() {
        // GitHub 先觸發：trigger() 回同一筆正在跑的紀錄（active），不會另外建立；之後只追蹤它
        Run github = run(3, Status.RUNNING, "補歷史", null);
        when(runs.trigger()).thenReturn(new ScreenerRunService.Trigger(github, true));
        when(store.find(3)).thenReturn(Optional.of(run(3, Status.COMPLETED, "完成", null)));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.SETTLED);
        verify(runs, times(1)).trigger();
        verify(store).find(3);
    }

    @Test
    void alreadyPublishedDoesNothingMore() {
        when(runs.trigger()).thenReturn(trigger(run(3, Status.COMPLETED, "完成", null)));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.SETTLED);
        assertThat(slept).isEmpty();
        verify(store, never()).find(3);
    }

    @Test
    void stuckProgressTriggersAgainToTakeOver() {
        Run stuck = run(5, Status.RUNNING, "補歷史", null);
        when(runs.trigger()).thenReturn(trigger(stuck), trigger(run(6, Status.COMPLETED, "完成", null)));
        when(store.find(5)).thenReturn(Optional.of(stuck));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.SETTLED);
        assertThat(slept).hasSize(5);
        verify(runs, times(2)).trigger();
    }

    @Test
    void waitingSourceIsLeftForTheNextSchedule() {
        when(runs.trigger()).thenReturn(trigger(run(8, Status.WAITING_SOURCE, null, "TWSE_MARGIN")));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.WAIT_NEXT);
        assertThat(slept).isEmpty();
        verify(runs, times(1)).trigger();
    }

    @Test
    void waitingSourceAtLastChanceIsMissed() {
        when(runs.trigger()).thenReturn(trigger(run(9, Status.WAITING_SOURCE, null, "TWSE_MARGIN")));
        assertThat(scheduler(true).follow(true)).isEqualTo(Outcome.MISSED);
    }

    @Test
    void sourceFailureRetriesEveryThreeMinutesUpToTenTimes() {
        when(runs.trigger()).thenReturn(trigger(run(4, Status.FAILED, null, "TPEX")));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.FAILED);
        assertThat(slept).hasSize(10).containsOnly(Duration.ofMinutes(3));
        verify(runs, times(11)).trigger();
    }

    @Test
    void sourceFailureThenSuccess() {
        when(runs.trigger()).thenReturn(trigger(run(4, Status.FAILED, null, "TPEX")),
                trigger(run(5, Status.COMPLETED, "完成", null)));
        assertThat(scheduler(true).follow(true)).isEqualTo(Outcome.SETTLED);
        assertThat(slept).containsExactly(Duration.ofMinutes(3));
    }

    @Test
    void failureWithoutSourceIsNotRetried() {
        when(runs.trigger()).thenReturn(trigger(run(4, Status.FAILED, null, null)));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.FAILED);
        verify(runs, times(1)).trigger();
    }

    @Test
    void triggerErrorIsReportedNotThrown() {
        when(runs.trigger()).thenThrow(new IllegalStateException("資料庫連不上"));
        assertThat(scheduler(true).follow(false)).isEqualTo(Outcome.FAILED);
    }

    // ------------------------------------------------------------ 背景執行 ----

    @Test
    void disabledDoesNothing() {
        ScreenerSelfScheduler s = scheduler(false);
        s.evening();
        s.lateEvening();
        s.lastChance();
        verify(runs, never()).trigger();
    }

    @Test
    void handsOffToBackgroundAndSkipsWhileStillFollowing() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(runs.trigger()).thenAnswer(inv -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return trigger(run(1, Status.COMPLETED, "完成", null));
        });
        ScreenerSelfScheduler s = scheduler(true);
        assertThat(s.start(false)).isTrue(); // 馬上回來，不等工作結束
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(s.start(false)).isFalse(); // 22:50 到了，22:10 那次還在追蹤
        release.countDown();
        s.shutdown();
        verify(runs, times(1)).trigger();
    }

    private static final class MutableClock extends Clock {
        Instant now = MONDAY.atTime(22, 10).atZone(TAIPEI).toInstant();

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
