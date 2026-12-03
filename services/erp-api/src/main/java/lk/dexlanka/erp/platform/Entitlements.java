package lk.dexlanka.erp.platform;

import java.sql.Array;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * V42: what a workspace's subscription allows today, read through the database function {@code workspace_plan} (the
 * single definition of the active subscription, shared with the seat-limit trigger). A workspace without a subscription
 * row is on the STANDARD plan: every module, unlimited seats, no trial, exactly as before V42.
 */
@Component
public class Entitlements {
    private final Store s;
    private final ModuleCatalog catalog;

    Entitlements(Store s, ModuleCatalog catalog) {
        this.s = s;
        this.catalog = catalog;
    }

    /**
     * A workspace's entitlement on {@code today} (the business date). {@code modules} always contains CORE. The trial
     * has ended (read-only) from {@code trialEndsOn} on.
     */
    public record Entitlement(
            String tenant,
            String status,
            String planCode,
            String planName,
            Set<String> modules,
            Integer seatLimit,
            LocalDate effectiveFrom,
            LocalDate trialEndsOn,
            LocalDate today) {
        public boolean includes(String module) {
            return modules.contains(module);
        }

        public boolean readOnly() {
            return trialEndsOn != null && !today.isBefore(trialEndsOn);
        }

        /** Days until the trial ends (0 once it has ended), or null without a trial. */
        public Long trialDaysLeft() {
            return trialEndsOn == null ? null : Math.max(0, ChronoUnit.DAYS.between(today, trialEndsOn));
        }
    }

    public Entitlement of(String tenant) {
        var row = s.one("""
                SELECT t.id,t.status,p.plan_code,p.plan_name,p.modules,p.seat_limit,p.effective_from,p.trial_ends_on,
                       platform_business_date() AS today
                FROM tenants t CROSS JOIN LATERAL workspace_plan(t.id, platform_business_date()) p
                WHERE t.id=?""", tenant);
        var modules = new LinkedHashSet<String>();
        modules.add(ModuleCatalog.CORE);
        var stored = Set.copyOf(strings(row.get("modules")));
        // Catalog order, so responses list modules the same way everywhere.
        for (String code : catalog.optionalCodes()) if (stored.contains(code)) modules.add(code);
        return new Entitlement(
                tenant,
                Store.str(row, "status"),
                Store.str(row, "plan_code"),
                Store.str(row, "plan_name"),
                java.util.Collections.unmodifiableSet(modules),
                row.get("seat_limit") == null ? null : ((Number) row.get("seat_limit")).intValue(),
                date(row.get("effective_from")),
                date(row.get("trial_ends_on")),
                date(row.get("today")));
    }

    /** Active users of the workspace (the seats in use). */
    public long seatsUsed(String tenant) {
        return s.db().queryForObject("SELECT COUNT(*) FROM users WHERE tenant_id=? AND active", Long.class, tenant);
    }

    /**
     * The {@code entitlements} object of {@code GET /api/auth/me}: the plan, the module codes (CORE included), seats,
     * the trial and whether the workspace is read-only. {@code seatsUsed} is filled in only when {@code withSeats} (the
     * workspace administrators); everyone else gets null.
     */
    public Map<String, Object> describe(String tenant, boolean withSeats) {
        var e = of(tenant);
        var result = new LinkedHashMap<String, Object>();
        result.put("plan", Map.of("code", e.planCode(), "name", e.planName()));
        result.put("modules", List.copyOf(e.modules()));
        result.put("seatLimit", e.seatLimit());
        result.put("seatsUsed", withSeats ? seatsUsed(tenant) : null);
        result.put(
                "trialEndsOn", e.trialEndsOn() == null ? null : e.trialEndsOn().toString());
        result.put("trialDaysLeft", e.trialDaysLeft());
        result.put("readOnly", e.readOnly());
        result.put("status", e.status());
        return result;
    }

    public static List<String> strings(Object value) {
        if (value == null) return List.of();
        if (value instanceof Array array) {
            try {
                return Arrays.stream((Object[]) array.getArray())
                        .map(String::valueOf)
                        .toList();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        if (value instanceof Object[] values)
            return Arrays.stream(values).map(String::valueOf).toList();
        throw new IllegalStateException("Unexpected array value " + value.getClass());
    }

    private static LocalDate date(Object value) {
        if (value == null) return null;
        if (value instanceof java.sql.Date d) return d.toLocalDate();
        if (value instanceof LocalDate d) return d;
        return LocalDate.parse(value.toString());
    }
}
