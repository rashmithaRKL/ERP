package lk.dexlanka.erp.accounting;

import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;

/**
 * Fiscal years (V79): twelve months from the first day of the workspace's start month ({@code fiscal_year_settings},
 * default April, the Sri Lankan year). A year is identified by the calendar year it starts in (its {@code key}): with an
 * April start, 2025 is 1 April 2025 – 31 March 2026, labelled {@code 2025/26}; with a January start it is labelled
 * {@code 2025}.
 */
final class FiscalCalendar {
    static final int DEFAULT_START_MONTH = 4;

    private FiscalCalendar() {}

    /** One fiscal year. */
    record Year(int key, String label, LocalDate start, LocalDate end) {
        Year previous() {
            return of(key - 1, start.getMonthValue());
        }

        Year next() {
            return of(key + 1, start.getMonthValue());
        }

        boolean contains(LocalDate date) {
            return !date.isBefore(start) && !date.isAfter(end);
        }

        Map<String, Object> toMap() {
            var out = new LinkedHashMap<String, Object>();
            out.put("key", key);
            out.put("label", label);
            out.put("start", start.toString());
            out.put("end", end.toString());
            return out;
        }
    }

    /** The year starting in calendar year {@code key} for a start month. */
    static Year of(int key, int startMonth) {
        LocalDate start = LocalDate.of(key, startMonth, 1);
        LocalDate end = start.plusYears(1).minusDays(1);
        String label = startMonth == 1 ? String.valueOf(key) : key + "/" + String.format("%02d", (key + 1) % 100);
        return new Year(key, label, start, end);
    }

    /** The year containing {@code date}. */
    static Year containing(LocalDate date, int startMonth) {
        return of(date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1, startMonth);
    }

    /** The tenant's start month (1–12; April when never set). */
    static int startMonth(Store s, String tenant) {
        var rows = s.list("SELECT start_month FROM fiscal_year_settings WHERE tenant_id=?", tenant);
        return rows.isEmpty() ? DEFAULT_START_MONTH : ((Number) rows.getFirst().get("start_month")).intValue();
    }

    static String monthName(int month) {
        return Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }
}
