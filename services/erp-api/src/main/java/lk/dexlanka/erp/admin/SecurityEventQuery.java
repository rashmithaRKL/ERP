package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.platform.Store.require;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.SecurityEvents;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * EP-1b: the workspace's sign-in history for administrators ({@code security_events} of its users): successful
 * sign-ins, wrong passwords, wrong two-step codes, lockouts and attempts refused while locked (V97: also activation
 * links issued, used and refused; V99: supervisor PINs refused at a till and approvers locked out), newest first, with the time, account, client address, result and the request's
 * correlation id. Keyset-paged ({@code created_at DESC, id
 * DESC}); filters: {@code event}, {@code q} (the account), {@code from}/{@code to} (Asia/Colombo calendar days,
 * inclusive). Sign-in names that match no account and platform operators belong to no workspace and are not listed.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class SecurityEventQuery {
    static final Set<String> EVENTS = Set.of(
            SecurityEvents.SIGN_IN_SUCCEEDED,
            SecurityEvents.SIGN_IN_FAILED,
            SecurityEvents.MFA_FAILED,
            SecurityEvents.ACCOUNT_LOCKED,
            SecurityEvents.SIGN_IN_BLOCKED,
            SecurityEvents.ACTIVATION_ISSUED,
            SecurityEvents.ACTIVATION_SUCCEEDED,
            SecurityEvents.ACTIVATION_FAILED,
            SecurityEvents.ACTIVATION_BLOCKED,
            SecurityEvents.POS_PIN_FAILED,
            SecurityEvents.POS_PIN_LOCKED);

    private final Store s;

    SecurityEventQuery(Store s) {
        this.s = s;
    }

    /** {@code {items, next, summary}}; {@code summary} counts the failures, lockouts and blocks of the last 24 hours. */
    public Map<String, Object> page(Actor a, String event, String q, String from, String to, int limit, String before) {
        a.allow();
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String kind = Queries.blankToNull(event);
        require(kind == null || EVENTS.contains(kind), "Unknown sign-in event");
        String f = Queries.blankToNull(from);
        String t = Queries.blankToNull(to);
        LocalDate fromDate = date(f, "from");
        LocalDate toDate = date(t, "to");
        require(
                fromDate == null || toDate == null || !toDate.isBefore(fromDate),
                "The end date must be on or after the start date");
        String like = Queries.like(q);
        String cursor = Queries.blankToNull(before);
        var rows = s.list(
                """
                SELECT e.id,e.created_at,e.event,e.account,e.detail,e.ip,e.user_agent,e.request_id,e.user_id,
                       u.name AS user_name
                FROM security_events e
                LEFT JOIN users u ON u.tenant_id=e.tenant_id AND u.id=e.user_id
                WHERE e.tenant_id=?
                  AND (?::text IS NULL OR e.event=?)
                  AND (?::text IS NULL OR e.account ILIKE ? OR u.name ILIKE ?)
                  AND (?::date IS NULL OR e.created_at >= (?::date)::timestamp AT TIME ZONE '%1$s')
                  AND (?::date IS NULL OR e.created_at < ((?::date) + 1)::timestamp AT TIME ZONE '%1$s')
                  AND (?::text IS NULL OR (e.created_at,e.id) <
                       (SELECT c.created_at,c.id FROM security_events c WHERE c.tenant_id=e.tenant_id AND c.id=?))
                ORDER BY e.created_at DESC,e.id DESC
                LIMIT ?""".formatted(AuditQuery.ZONE),
                a.tenant(),
                kind,
                kind,
                like,
                like,
                like,
                f,
                f,
                t,
                t,
                cursor,
                cursor,
                limit + 1);
        var page = new LinkedHashMap<String, Object>(Queries.page(rows, limit));
        page.put("summary", s.one("""
                        SELECT COUNT(*) FILTER (WHERE event IN ('SIGN_IN_FAILED','MFA_FAILED','ACTIVATION_FAILED','POS_PIN_FAILED')) AS failures,
                               COUNT(*) FILTER (WHERE event IN ('ACCOUNT_LOCKED','POS_PIN_LOCKED')) AS lockouts,
                               COUNT(*) FILTER (WHERE event IN ('SIGN_IN_BLOCKED','ACTIVATION_BLOCKED')) AS blocked
                        FROM security_events WHERE tenant_id=? AND created_at > now() - interval '24 hours'""", a.tenant()));
        return page;
    }

    private static LocalDate date(String value, String name) {
        if (value == null) return null;
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a yyyy-MM-dd date for '" + name + "'");
        }
    }
}
