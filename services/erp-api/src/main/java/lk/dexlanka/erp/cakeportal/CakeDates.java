package lk.dexlanka.erp.cakeportal;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * V131 pickup rules of the order page, in Asia/Colombo time: at least the lead time ahead (the product's, else the
 * shop's, in whole days), on an opening day, within opening hours on the slot grid, at most {@code maxDaysAhead} ahead,
 * and never sooner than {@value #MIN_HOURS} hours from now. The daily cake limit is checked against the database
 * ({@link CakePortalRequests#dayFull}).
 */
final class CakeDates {
    static final int MIN_HOURS = 2;

    private CakeDates() {}

    record Rules(int leadDays, int maxDaysAhead, String openDays, LocalTime opens, LocalTime closes, int slotMinutes) {
        static Rules of(Map<String, Object> settings) {
            return new Rules(
                    ((Number) settings.get("lead_days")).intValue(),
                    ((Number) settings.get("max_days_ahead")).intValue(),
                    (String) settings.get("open_days"),
                    time(settings.get("opens_at")),
                    time(settings.get("closes_at")),
                    ((Number) settings.get("slot_minutes")).intValue());
        }

        boolean open(LocalDate date) {
            return openDays.indexOf((char) ('0' + date.getDayOfWeek().getValue())) >= 0;
        }
    }

    /** The earliest day a cake with this lead time can be picked up (an opening day), or null when none is in range. */
    static LocalDate earliest(Rules r, Integer productLead, LocalDateTime now) {
        int lead = productLead != null ? productLead : r.leadDays();
        LocalDate last = now.toLocalDate().plusDays(r.maxDaysAhead());
        for (LocalDate d = now.toLocalDate().plusDays(lead); !d.isAfter(last); d = d.plusDays(1))
            if (r.open(d) && !slots(r, d, now).isEmpty()) return d;
        return null;
    }

    /** The pickup times of a day ("HH:mm", opening time to closing time on the slot grid), past ones left out. */
    static List<String> slots(Rules r, LocalDate date, LocalDateTime now) {
        var out = new ArrayList<String>();
        LocalDateTime soonest = now.plusHours(MIN_HOURS);
        for (LocalTime t = r.opens(); !t.isAfter(r.closes()); t = t.plusMinutes(r.slotMinutes())) {
            if (!LocalDateTime.of(date, t).isBefore(soonest)) out.add(t.toString());
            if (t.plusMinutes(r.slotMinutes()).isBefore(t)) break; // past midnight
        }
        return out;
    }

    /** Why a pickup time is refused, or null when it is allowed. */
    static String refusal(Rules r, Integer productLead, LocalDateTime now, LocalDateTime pickup) {
        int lead = productLead != null ? productLead : r.leadDays();
        LocalDate day = pickup.toLocalDate();
        if (day.isBefore(now.toLocalDate().plusDays(lead)))
            return lead == 0
                    ? "Choose a pickup time from today"
                    : "This cake needs " + lead + (lead == 1 ? " day" : " days") + " notice. Choose a later date";
        if (day.isAfter(now.toLocalDate().plusDays(r.maxDaysAhead())))
            return "Orders are taken up to " + r.maxDaysAhead() + " days ahead";
        if (!r.open(day)) return "The shop is closed on that day. Choose another date";
        LocalTime t = pickup.toLocalTime();
        if (t.isBefore(r.opens()) || t.isAfter(r.closes()))
            return "Choose a pickup time between " + r.opens() + " and " + r.closes();
        long minutes = java.time.Duration.between(r.opens(), t).toMinutes();
        if (minutes % r.slotMinutes() != 0 || t.getSecond() != 0) return "Choose one of the pickup times shown";
        if (pickup.isBefore(now.plusHours(MIN_HOURS)))
            return "Choose a pickup time at least " + MIN_HOURS + " hours from now";
        return null;
    }

    private static LocalTime time(Object v) {
        if (v instanceof java.sql.Time t) return t.toLocalTime();
        if (v instanceof LocalTime t) return t;
        return LocalTime.parse(v.toString());
    }
}
