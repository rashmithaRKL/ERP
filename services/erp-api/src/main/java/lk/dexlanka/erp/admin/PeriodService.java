package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.platform.Store.require;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Accounting period administration on {@code financial_periods}: a period ends on {@code end_date} and starts the day
 * after the previous period's end. Posting rules and period activity use the journal entry's posting date.
 *
 * <p>ADMIN and FINANCE administer periods. Periods close in date order once their end date has been reached. Only the
 * most recently closed period can be reopened, with an audited reason. Close a reopened period before a later one.
 *
 * <p>EP-1c: closing also runs the reconciliation checklist through {@link PeriodCloseGuard}: while a blocking check
 * fails the close is refused (409) unless a second FINANCE or ADMIN user approved an override for the failing checks;
 * the override used is named in the audit and in the result ({@code overrideId}).
 */
@Service
public class PeriodService {
    private final Store s;
    private final ObjectProvider<PeriodCloseGuard> guard;

    PeriodService(Store s, ObjectProvider<PeriodCloseGuard> guard) {
        this.s = s;
        this.guard = guard;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> periods(Actor a) {
        a.allow("FINANCE");
        var items = s.list("""
                SELECT x.end_date::text AS id,x.end_date::text AS end_date,x.start_date::text AS start_date,x.closed,x.closed_at,x.reopened_at,x.reopen_reason,x.created_at,
                       cu.name AS closed_by,ru.name AS reopened_by,
                       (SELECT COUNT(*) FROM journal_entries e WHERE e.tenant_id=x.tenant_id AND in_company(e.company_id)
                          AND e.posting_date<=x.end_date AND (x.start_date IS NULL OR e.posting_date>=x.start_date)) AS journal_entries,
                       (SELECT COALESCE(SUM(l.debit),0) FROM journal_lines l
                          JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                          WHERE l.tenant_id=x.tenant_id AND in_company(l.company_id) AND e.posting_date<=x.end_date
                            AND (x.start_date IS NULL OR e.posting_date>=x.start_date)) AS journal_total
                FROM (SELECT p.*,lag(p.end_date) OVER (ORDER BY p.end_date)+1 AS start_date
                      FROM financial_periods p WHERE p.tenant_id=? AND in_company(p.company_id)) x
                LEFT JOIN users cu ON cu.id=x.closed_by
                LEFT JOIN users ru ON ru.id=x.reopened_by
                ORDER BY x.end_date DESC
                LIMIT 120""", a.tenant());
        var result = new LinkedHashMap<String, Object>();
        LocalDate today = Store.today();
        result.put("items", items);
        result.put("today", today.toString());
        result.put("latestClosed", latestClosed(a));
        result.put(
                "postingBlocked",
                !s.list(
                                "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed=true AND end_date>=?",
                                a.tenant(),
                                today)
                        .isEmpty());
        return result;
    }

    @Transactional
    public Map<String, Object> close(Actor a, AdminCommands.ClosePeriod c, String key) {
        a.allow("FINANCE");
        LocalDate end = date(c.endDate());
        return s.once(a, key, "close-period:" + end, c, () -> {
            LocalDate today = Store.today();
            require(!end.isAfter(today), "A period can be closed once its end date has been reached");
            String latest = latestClosed(a);
            require(
                    latest == null || end.isAfter(LocalDate.parse(latest)),
                    "Periods close in order: choose an end date after " + latest + ", the latest closed period");
            var reopened = s.list(
                    "SELECT end_date::text AS end_date FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND NOT closed AND end_date<? ORDER BY end_date LIMIT 1",
                    a.tenant(),
                    end);
            require(
                    reopened.isEmpty(),
                    "Close the reopened period ending "
                            + reopened.stream()
                                    .findFirst()
                                    .map(r -> r.get("end_date"))
                                    .orElse("")
                            + " first");
            var gate = guard.getIfAvailable();
            var outcome = gate == null ? PeriodCloseGuard.Outcome.CLEAN : gate.beforeClose(a, end);
            s.db().update("""
                            INSERT INTO financial_periods(tenant_id,end_date,closed,closed_by,closed_at) VALUES(?,?,true,?,now())
                            ON CONFLICT (tenant_id,company_id,end_date) DO UPDATE SET closed=true,closed_by=EXCLUDED.closed_by,closed_at=now()""", a.tenant(), end, a.id());
            s.audit(
                    a,
                    "PERIOD_CLOSED",
                    "Period to " + end,
                    (latest == null ? "All postings" : "Postings after " + latest) + " up to " + end
                            + " are closed"
                            + (end.equals(today) ? "; no postings are accepted for the rest of today" : "")
                            + outcome.note(),
                    "FINANCIAL_PERIOD",
                    end.toString(),
                    Map.of("closed", false),
                    Map.of("closed", true));
            var out = new LinkedHashMap<String, Object>();
            out.put("endDate", end.toString());
            out.put("closed", true);
            if (outcome.overrideId() != null) out.put("overrideId", outcome.overrideId());
            return out;
        });
    }

    @Transactional
    public Map<String, Object> reopen(Actor a, AdminCommands.ReopenPeriod c, String key) {
        a.allow("FINANCE");
        return s.once(a, key, "reopen-period", c, () -> {
            String latest = latestClosed(a);
            require(latest != null, "There is no closed period to reopen");
            s.db().update(
                            "UPDATE financial_periods SET closed=false,reopened_by=?,reopened_at=now(),reopen_reason=? WHERE tenant_id=? AND end_date=?::date",
                            a.id(),
                            c.reason().strip(),
                            a.tenant(),
                            latest);
            s.audit(
                    a,
                    "PERIOD_REOPENED",
                    "Period to " + latest,
                    c.reason().strip(),
                    "FINANCIAL_PERIOD",
                    latest,
                    Map.of("closed", true),
                    Map.of("closed", false, "reopen_reason", c.reason().strip()));
            return Map.of("endDate", latest, "closed", false);
        });
    }

    private String latestClosed(Actor a) {
        return s.db().queryForObject(
                        "SELECT MAX(end_date)::text FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed",
                        String.class,
                        a.tenant());
    }

    private static LocalDate date(String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid yyyy-MM-dd end date");
        }
    }
}
