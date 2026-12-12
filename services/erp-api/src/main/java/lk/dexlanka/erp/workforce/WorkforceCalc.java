package lk.dexlanka.erp.workforce;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lk.dexlanka.erp.routing.CalendarService;

/**
 * Pure time arithmetic of the V82 workforce module (no database): shift lengths, interval unions and intersections,
 * leave day fractions and the daily/weekly overtime rules. All local times are Asia/Colombo ({@link #ZONE}).
 *
 * <p><b>Overtime</b>: on each day, attended time above the workspace's daily threshold is daily overtime. Over an ISO
 * week, the attended time that is not already daily overtime and exceeds the weekly threshold is weekly overtime (so no
 * minute is counted twice). Overtime = daily + weekly; normal time = attended − overtime.
 */
final class WorkforceCalc {
    static final ZoneId ZONE = CalendarService.ZONE;

    private WorkforceCalc() {}

    /** A shift pattern: local start and end (end at or before start = ends the next day), unpaid break minutes. */
    record Shift(LocalTime start, LocalTime end, int breakMinutes) {
        /** Shift length in minutes; equal start and end mean 24 hours. */
        long lengthMinutes() {
            long minutes = Duration.between(start, end).toMinutes();
            return minutes <= 0 ? minutes + 1440 : minutes;
        }

        /** Rostered (paid) minutes: the length less the unpaid break. */
        long rosteredMinutes() {
            return Math.max(0, lengthMinutes() - breakMinutes);
        }

        Instant startOn(LocalDate date) {
            return date.atTime(start).atZone(ZONE).toInstant();
        }

        Instant endOn(LocalDate date) {
            return startOn(date).plus(Duration.ofMinutes(lengthMinutes()));
        }
    }

    /** A time span {@code [start, end)}. */
    record Span(Instant start, Instant end) {
        long seconds() {
            return Math.max(0, Duration.between(start, end).getSeconds());
        }
    }

    /** Sorted union of overlapping or touching spans (empty spans dropped). */
    static List<Span> union(List<Span> spans) {
        var sorted = spans.stream()
                .filter(s -> s.end().isAfter(s.start()))
                .sorted(Comparator.comparing(Span::start))
                .toList();
        var out = new ArrayList<Span>();
        for (var s : sorted) {
            if (!out.isEmpty() && !s.start().isAfter(out.getLast().end())) {
                var last = out.removeLast();
                out.add(new Span(last.start(), s.end().isAfter(last.end()) ? s.end() : last.end()));
            } else out.add(s);
        }
        return out;
    }

    /** Seconds covered by the union of {@code spans}. */
    static long measure(List<Span> spans) {
        return union(spans).stream().mapToLong(Span::seconds).sum();
    }

    /** Seconds covered by both unions (the intersection). */
    static long overlap(List<Span> a, List<Span> b) {
        long total = 0;
        var x = union(a);
        var y = union(b);
        int i = 0, j = 0;
        while (i < x.size() && j < y.size()) {
            var p = x.get(i);
            var q = y.get(j);
            var start = p.start().isAfter(q.start()) ? p.start() : q.start();
            var end = p.end().isBefore(q.end()) ? p.end() : q.end();
            if (end.isAfter(start)) total += Duration.between(start, end).getSeconds();
            if (p.end().isBefore(q.end())) i++;
            else j++;
        }
        return total;
    }

    /** Daily overtime seconds: attended time above the daily threshold. */
    static long dailyOvertime(long attendedSeconds, long dailyThresholdMinutes) {
        return Math.max(0, attendedSeconds - dailyThresholdMinutes * 60);
    }

    /**
     * Weekly overtime seconds on top of daily overtime: the week's attended time not already counted as daily overtime,
     * above the weekly threshold.
     */
    static long weeklyOvertime(long weekAttendedSeconds, long weekDailyOvertimeSeconds, long weeklyThresholdMinutes) {
        return Math.max(0, weekAttendedSeconds - weekDailyOvertimeSeconds - weeklyThresholdMinutes * 60);
    }

    /** ISO weekday bit (bit 0 = Monday … bit 6 = Sunday) of {@code date} is set in {@code mask}. */
    static boolean on(int mask, LocalDate date) {
        return (mask >> (date.getDayOfWeek().getValue() - 1) & 1) == 1;
    }

    /** The mask of ISO weekdays 1..7. */
    static int mask(List<Integer> weekdays) {
        int mask = 0;
        for (int d : weekdays) mask |= 1 << (d - 1);
        return mask;
    }

    /** ISO weekdays 1..7 of a mask. */
    static List<Integer> weekdays(int mask) {
        var out = new ArrayList<Integer>();
        for (int d = 1; d <= 7; d++) if ((mask >> (d - 1) & 1) == 1) out.add(d);
        return out;
    }

    /** The Monday of the ISO week of {@code date}. */
    static LocalDate monday(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /**
     * The fraction of {@code date} a leave request covers: 0 outside the range or on a weekday leave does not count, 0.5
     * on a half day (the first day with {@code startHalf}, the last with {@code endHalf}; a one-day request with either
     * flag), otherwise 1.
     */
    static BigDecimal leaveFraction(
            LocalDate date, LocalDate start, LocalDate end, boolean startHalf, boolean endHalf, int leaveWeekdays) {
        if (date.isBefore(start) || date.isAfter(end) || !on(leaveWeekdays, date)) return BigDecimal.ZERO;
        boolean half = (date.equals(start) && startHalf) || (date.equals(end) && endHalf);
        return half ? new BigDecimal("0.5") : BigDecimal.ONE;
    }

    /** Leave days of a request: the sum of {@link #leaveFraction} over its dates. */
    static BigDecimal leaveDays(LocalDate start, LocalDate end, boolean startHalf, boolean endHalf, int leaveWeekdays) {
        var total = BigDecimal.ZERO;
        for (var d = start; !d.isAfter(end); d = d.plusDays(1))
            total = total.add(leaveFraction(d, start, end, startHalf, endHalf, leaveWeekdays));
        return total;
    }

    /** Seconds → minutes with two decimals. */
    static BigDecimal minutes(long seconds) {
        return BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
    }

    /** Seconds → hours with two decimals. */
    static BigDecimal hours(long seconds) {
        return BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(3600), 2, RoundingMode.HALF_UP);
    }

    /** A local date-time string ({@code yyyy-MM-ddTHH:mm[:ss]}) in Asia/Colombo as an instant. */
    static Instant local(String value) {
        return LocalDateTime.parse(value).atZone(ZONE).toInstant();
    }

    /** The Asia/Colombo date of an instant. */
    static LocalDate dateOf(Instant instant) {
        return instant.atZone(ZONE).toLocalDate();
    }
}
