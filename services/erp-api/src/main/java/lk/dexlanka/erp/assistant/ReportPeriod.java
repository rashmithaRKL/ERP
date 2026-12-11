package lk.dexlanka.erp.assistant;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The reporting period named in a report request ("last quarter", "November 2026", "Q1", "2025", two ISO dates). A
 * request without a period covers the calendar year to date. The end never passes today.
 */
record ReportPeriod(LocalDate from, LocalDate to, String label) {
    static final int MAX_YEARS = 5;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final Pattern ISO_DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Pattern QUARTER = Pattern.compile("\\bq([1-4])(?:\\s*(?:of\\s+)?(\\d{4}))?\\b");
    private static final Pattern LAST_N =
            Pattern.compile("\\b(?:last|past|previous)\\s+(\\d{1,3})\\s+(day|week|month)s?\\b");
    private static final Pattern MONTH = Pattern.compile(
            "\\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\b(?:\\s+(\\d{4}))?");
    private static final Pattern YEAR = Pattern.compile("\\b(?:fy\\s*)?(20\\d{2}|19\\d{2})\\b");

    /** The period of {@code question}, or null when it names an impossible one (an end before its start). */
    static ReportPeriod parse(String question, LocalDate today) {
        String lower = question.toLowerCase(Locale.ROOT);
        var iso = ISO_DATE.matcher(lower);
        if (iso.find()) {
            try {
                LocalDate from = LocalDate.parse(iso.group());
                LocalDate to = iso.find() ? LocalDate.parse(iso.group()) : from;
                return bounded(from, to, today, null);
            } catch (DateTimeParseException e) {
                return null;
            }
        }
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate quarterStart = quarterStart(today);
        LocalDate yearStart = today.withDayOfYear(1);
        var lastN = LAST_N.matcher(lower);
        if (lastN.find()) {
            int n = Math.max(1, Integer.parseInt(lastN.group(1)));
            LocalDate from = switch (lastN.group(2)) {
                case "day" -> today.minusDays(n - 1L);
                case "week" -> today.minusWeeks(n).plusDays(1);
                default -> today.minusMonths(n).plusDays(1);
            };
            return bounded(from, today, today, "Last " + n + " " + lastN.group(2) + (n == 1 ? "" : "s"));
        }
        if (lower.contains("today")) return bounded(today, today, today, "Today");
        if (lower.contains("yesterday")) return bounded(today.minusDays(1), today.minusDays(1), today, "Yesterday");
        if (lower.contains("this week")) return bounded(monday, today, today, "This week to date");
        if (lower.contains("last week") || lower.contains("previous week"))
            return bounded(monday.minusWeeks(1), monday.minusDays(1), today, "Last week");
        if (lower.contains("this month") || lower.contains("month to date") || lower.contains("mtd"))
            return bounded(monthStart, today, today, "This month to date");
        if (lower.contains("last month") || lower.contains("previous month")) {
            LocalDate start = monthStart.minusMonths(1);
            return bounded(start, monthStart.minusDays(1), today, monthName(start));
        }
        if (lower.contains("this quarter") || lower.contains("quarter to date"))
            return bounded(quarterStart, today, today, quarterName(quarterStart) + " to date");
        if (lower.contains("last quarter") || lower.contains("previous quarter")) {
            LocalDate start = quarterStart.minusMonths(3);
            return bounded(start, quarterStart.minusDays(1), today, quarterName(start));
        }
        if (lower.contains("last year") || lower.contains("previous year")) {
            LocalDate start = yearStart.minusYears(1);
            return bounded(start, yearStart.minusDays(1), today, Integer.toString(start.getYear()));
        }
        var quarter = QUARTER.matcher(lower);
        if (quarter.find()) {
            int q = Integer.parseInt(quarter.group(1));
            int year = quarter.group(2) != null ? Integer.parseInt(quarter.group(2)) : today.getYear();
            LocalDate start = LocalDate.of(year, (q - 1) * 3 + 1, 1);
            if (quarter.group(2) == null && start.isAfter(today)) start = start.minusYears(1);
            return bounded(start, start.plusMonths(3).minusDays(1), today, quarterName(start));
        }
        var month = MONTH.matcher(lower);
        while (month.find()) {
            // "may" is also a verb: only take it with a year or after "for"/"in".
            if (month.group(1).equals("may") && month.group(2) == null && !precededByPeriodWord(lower, month)) continue;
            Month m = month(month.group(1));
            int year = month.group(2) != null ? Integer.parseInt(month.group(2)) : today.getYear();
            LocalDate start = LocalDate.of(year, m, 1);
            if (month.group(2) == null && start.isAfter(today)) start = start.minusYears(1);
            return bounded(start, YearMonth.from(start).atEndOfMonth(), today, monthName(start));
        }
        var year = YEAR.matcher(lower);
        if (year.find()) {
            LocalDate start = LocalDate.of(Integer.parseInt(year.group(1)), 1, 1);
            return bounded(start, start.plusYears(1).minusDays(1), today, year.group(1));
        }
        return bounded(yearStart, today, today, "Year to date");
    }

    /** Whether {@code question} names a period at all (so a bare "and last month?" can follow a report). */
    static boolean mentions(String question) {
        String lower = question.toLowerCase(Locale.ROOT);
        return ISO_DATE.matcher(lower).find()
                || QUARTER.matcher(lower).find()
                || LAST_N.matcher(lower).find()
                || YEAR.matcher(lower).find()
                || MONTH.matcher(lower).find()
                || lower.matches(
                        ".*\\b(today|yesterday|(this|last|previous) (week|month|quarter|year)|year to date|ytd|mtd)\\b.*");
    }

    private static ReportPeriod bounded(LocalDate from, LocalDate to, LocalDate today, String label) {
        if (to.isAfter(today)) to = today;
        if (from.isAfter(to) || from.getYear() < 1900) return null;
        if (from.isBefore(to.minusYears(MAX_YEARS)))
            from = to.minusYears(MAX_YEARS).plusDays(1);
        return new ReportPeriod(from, to, label == null ? range(from, to) : label);
    }

    private static boolean precededByPeriodWord(String lower, Matcher month) {
        String before = lower.substring(0, month.start()).stripTrailing();
        return before.endsWith("for") || before.endsWith("in") || before.endsWith("of") || before.endsWith("during");
    }

    private static Month month(String name) {
        for (Month m : Month.values()) if (m.name().toLowerCase(Locale.ROOT).startsWith(name.substring(0, 3))) return m;
        throw new IllegalArgumentException(name);
    }

    private static LocalDate quarterStart(LocalDate day) {
        return day.with(IsoFields.DAY_OF_QUARTER, 1);
    }

    private static String quarterName(LocalDate start) {
        return "Q" + start.get(IsoFields.QUARTER_OF_YEAR) + " " + start.getYear();
    }

    private static String monthName(LocalDate start) {
        return start.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + start.getYear();
    }

    static String range(LocalDate from, LocalDate to) {
        return from.equals(to) ? DAY.format(from) : DAY.format(from) + " – " + DAY.format(to);
    }

    static String day(LocalDate date) {
        return DAY.format(date);
    }

    /** "1 Jan 2026 – 11 Dec 2026", with the named label first when there is one. */
    String describe() {
        String dates = range(from, to);
        return label.equals(dates) ? dates : label + " (" + dates + ")";
    }

    long days() {
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    /**
     * The period to compare with: the same dates a year earlier for a year-to-date or calendar-year period, the same
     * number of whole months before a period of whole months, otherwise the same number of days just before.
     */
    ReportPeriod previous() {
        if (from.getDayOfYear() == 1 && from.getYear() == to.getYear()) {
            LocalDate start = from.minusYears(1);
            return new ReportPeriod(start, to.minusYears(1), "Same period " + start.getYear());
        }
        boolean wholeMonths = from.getDayOfMonth() == 1
                && (to.equals(YearMonth.from(to).atEndOfMonth())
                        || YearMonth.from(to).equals(YearMonth.from(from)));
        if (wholeMonths) {
            long months = ChronoUnit.MONTHS.between(YearMonth.from(from), YearMonth.from(to)) + 1;
            LocalDate start = from.minusMonths(months);
            LocalDate end = YearMonth.from(to).equals(YearMonth.from(from))
                            && !to.equals(YearMonth.from(to).atEndOfMonth())
                    ? start.plusDays(ChronoUnit.DAYS.between(from, to))
                    : from.minusDays(1);
            return new ReportPeriod(start, end, "Previous period");
        }
        long length = days();
        return new ReportPeriod(from.minusDays(length), from.minusDays(1), "Previous period");
    }
}
