package lk.dexlanka.erp.workforce;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** V52 timesheet arithmetic without a database: shifts across midnight, overtime thresholds, leave half days. */
class WorkforceCalcTest {
    private static final int MON_SAT = WorkforceCalc.mask(List.of(1, 2, 3, 4, 5, 6));

    @Test
    void aNightShiftEndsTheNextDay() {
        var night = new WorkforceCalc.Shift(LocalTime.of(22, 0), LocalTime.of(6, 0), 30);
        assertThat(night.lengthMinutes()).isEqualTo(480);
        assertThat(night.rosteredMinutes()).isEqualTo(450);
        var day = new WorkforceCalc.Shift(LocalTime.of(6, 0), LocalTime.of(14, 0), 30);
        assertThat(day.lengthMinutes()).isEqualTo(480);
        // Clock-in Monday 22:00, clock-out Tuesday 06:30 belongs to Monday.
        var in = WorkforceCalc.local("2030-03-04T22:00");
        var out = WorkforceCalc.local("2030-03-05T06:30");
        assertThat(WorkforceCalc.dateOf(in)).isEqualTo(LocalDate.of(2030, 3, 4));
        assertThat(out.getEpochSecond() - in.getEpochSecond()).isEqualTo(510 * 60);
    }

    @Test
    void dailyThenWeeklyOvertime() {
        // 9.5 h attended with an 8 h daily threshold: 1.5 h daily overtime.
        assertThat(WorkforceCalc.dailyOvertime(570 * 60, 480)).isEqualTo(90 * 60);
        assertThat(WorkforceCalc.dailyOvertime(450 * 60, 480)).isZero();
        // 54 h in a week, 6 h of it already daily overtime, 45 h weekly threshold: 3 h more.
        assertThat(WorkforceCalc.weeklyOvertime(54 * 3600, 6 * 3600, 2700)).isEqualTo(3 * 3600);
        assertThat(WorkforceCalc.weeklyOvertime(40 * 3600, 0, 2700)).isZero();
    }

    @Test
    void leaveCountsWorkspaceLeaveWeekdaysAndHalfDays() {
        var wednesday = LocalDate.of(2030, 3, 6);
        var friday = LocalDate.of(2030, 3, 8);
        assertThat(WorkforceCalc.leaveDays(wednesday, friday, true, true, MON_SAT))
                .isEqualByComparingTo("2");
        assertThat(WorkforceCalc.leaveDays(wednesday, wednesday, true, false, MON_SAT))
                .isEqualByComparingTo("0.5");
        // Monday to Sunday: the Sunday is not a leave day.
        assertThat(WorkforceCalc.leaveDays(LocalDate.of(2030, 3, 4), LocalDate.of(2030, 3, 10), false, false, MON_SAT))
                .isEqualByComparingTo("6");
        assertThat(WorkforceCalc.leaveFraction(
                        LocalDate.of(2030, 3, 10),
                        LocalDate.of(2030, 3, 4),
                        LocalDate.of(2030, 3, 10),
                        false,
                        false,
                        MON_SAT))
                .isEqualTo(BigDecimal.ZERO);
    }

    @Test
    void weekdayMasksAndMondays() {
        assertThat(WorkforceCalc.weekdays(MON_SAT)).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(WorkforceCalc.monday(LocalDate.of(2030, 3, 10))).isEqualTo(LocalDate.of(2030, 3, 4));
        assertThat(WorkforceCalc.on(MON_SAT, LocalDate.of(2030, 3, 9))).isTrue();
        assertThat(WorkforceCalc.on(MON_SAT, LocalDate.of(2030, 3, 10))).isFalse();
        assertThat(WorkforceCalc.hours(5400)).isEqualByComparingTo("1.50");
    }

    @Test
    void overlappingSpansAreCountedOnce() {
        var a = new WorkforceCalc.Span(
                WorkforceCalc.local("2030-03-04T06:00"), WorkforceCalc.local("2030-03-04T09:00"));
        var b = new WorkforceCalc.Span(
                WorkforceCalc.local("2030-03-04T08:00"), WorkforceCalc.local("2030-03-04T10:00"));
        var attended = new WorkforceCalc.Span(
                WorkforceCalc.local("2030-03-04T06:00"), WorkforceCalc.local("2030-03-04T14:00"));
        assertThat(WorkforceCalc.measure(WorkforceCalc.union(List.of(a, b)))).isEqualTo(4 * 3600);
        assertThat(WorkforceCalc.overlap(List.of(a, b), List.of(attended))).isEqualTo(4 * 3600);
    }
}
