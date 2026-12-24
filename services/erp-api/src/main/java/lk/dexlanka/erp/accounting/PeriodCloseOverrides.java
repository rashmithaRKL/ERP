package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.admin.PeriodCloseGuard;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * EP-1c period close overrides and the reconciliation gate of every period close ({@link PeriodCloseGuard}).
 *
 * <p>Every close, through {@code /api/admin/periods/close} or from the checklist, recomputes the V28 checklist inside the
 * close command. While a BLOCKING check (other than the period order, which {@code PeriodService} rules itself) fails,
 * the close is refused with HTTP 409 listing the failing checks, unless an override for the period is APPROVED and
 * covers every check that fails now. An override is requested by a FINANCE or ADMIN user with a reason, recording the
 * failing checks; a different FINANCE or ADMIN user approves it (the approval-policy rule: an approving role, never the
 * requester, ADMIN included). The close that uses it marks it USED with the checks that still failed. A new request
 * supersedes an open one (CANCELLED); a clean close cancels any open override of the period. Every step is audited.
 */
@Service
public class PeriodCloseOverrides implements PeriodCloseGuard {
    static final String DOCUMENT_TYPE = "PERIOD_CLOSE_OVERRIDE";

    private final Store s;
    private final PeriodCloseQuery query;

    PeriodCloseOverrides(Store s, PeriodCloseQuery query) {
        this.s = s;
        this.query = query;
    }

    /** Who may approve an override requested by {@code requester}: FINANCE and ADMIN, never the requester. */
    static ApprovalPolicyService.Decision approvers(String requester) {
        return new ApprovalPolicyService.Decision(DOCUMENT_TYPE, true, null, List.of(FINANCE), requester);
    }

    // ------------------------------------------------------------------ commands

    @Transactional
    public Map<String, Object> request(Actor a, String end, PeriodCloseCommands.OverrideRequest c, String key) {
        a.allow(FINANCE);
        LocalDate e = AccountingRules.date(end, "period end date");
        return s.once(a, key, "close-override:" + e, c, () -> {
            var checklist = query.compute(a, e);
            var period = checklist.period();
            require(!period.closed(), "The period ending " + e + " is closed");
            require(period.ended(), "The period ends on " + e + "; it can be closed from that day");
            var failing = checklist.failing();
            require(
                    !failing.isEmpty(),
                    "Every blocking check passes for the period ending " + e + "; close it without an override");
            int superseded = s.db().update("""
                            UPDATE period_close_overrides SET status='CANCELLED',cancelled_at=now()
                            WHERE tenant_id=? AND period_end=? AND status IN ('REQUESTED','APPROVED')""", a.tenant(), e);
            String id = Store.id();
            String reason = c.reason().strip();
            s.db().update("""
                            INSERT INTO period_close_overrides(id,tenant_id,period_end,reason,failing_checks,status,requested_by)
                            VALUES(?,?,?,?,?::jsonb,'REQUESTED',?)""", id, a.tenant(), e, reason, s.encode(failing), a.id());
            s.audit(
                    a,
                    "PERIOD_CLOSE_OVERRIDE_REQUESTED",
                    "Period to " + e,
                    "Override of " + titles(failing) + " requested: " + reason
                            + (superseded > 0 ? " (replaces the earlier request)" : ""));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("periodEnd", e.toString());
            out.put("status", "REQUESTED");
            out.put("failingChecks", failing);
            return out;
        });
    }

    @Transactional
    public Map<String, Object> approve(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "close-override-approve:" + id, Map.of(), () -> {
            var o = s.one(
                    "SELECT * FROM period_close_overrides WHERE tenant_id=? AND in_company(period_close_overrides.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    id);
            require("REQUESTED".equals(o.get("status")), "Only a requested override can be approved");
            if (!approvers(str(o, "requested_by")).roleMayApprove(a))
                throw new AccessDeniedException("Your role cannot perform this action");
            require(
                    !a.id().equals(o.get("requested_by")),
                    "A different finance user or administrator must approve this override");
            LocalDate e = LocalDate.parse(o.get("period_end").toString());
            require(!query.period(a, e).closed(), "The period ending " + e + " is already closed");
            s.db().update(
                            "UPDATE period_close_overrides SET status='APPROVED',approved_by=?,approved_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "PERIOD_CLOSE_OVERRIDE_APPROVED",
                    "Period to " + e,
                    "Override of " + titles(checks(o.get("failing_checks"))) + " approved; requested by "
                            + name(str(o, "requested_by")) + ": " + o.get("reason"));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("periodEnd", e.toString());
            out.put("status", "APPROVED");
            return out;
        });
    }

    // ------------------------------------------------------------------ the gate

    @Override
    public Outcome beforeClose(Actor a, LocalDate end) {
        var checklist = query.compute(a, end);
        var failing = checklist.failing();
        var open = s.list(
                "SELECT * FROM period_close_overrides WHERE tenant_id=? AND in_company(period_close_overrides.company_id) AND period_end=? AND status IN ('REQUESTED','APPROVED') FOR UPDATE",
                a.tenant(),
                end);
        if (failing.isEmpty()) {
            if (!open.isEmpty())
                s.db().update(
                                "UPDATE period_close_overrides SET status='CANCELLED',cancelled_at=now() WHERE tenant_id=? AND period_end=? AND status IN ('REQUESTED','APPROVED')",
                                a.tenant(),
                                end);
            return Outcome.CLEAN;
        }
        var approved = open.stream()
                .filter(o -> "APPROVED".equals(o.get("status")))
                .findFirst()
                .orElse(null);
        if (approved == null)
            throw refused(
                    end,
                    failing,
                    open.isEmpty()
                            ? "Request a close override with a reason in Accounting → Period close; a different finance"
                                    + " user or administrator must approve it."
                            : "The close override requested by " + name(str(open.getFirst(), "requested_by"))
                                    + " is waiting for approval by a different finance user or administrator.");
        var covered = codes(approved.get("failing_checks"));
        var uncovered =
                failing.stream().filter(f -> !covered.contains(str(f, "code"))).toList();
        if (!uncovered.isEmpty())
            throw refused(
                    end,
                    failing,
                    "The approved override does not cover " + titles(uncovered)
                            + ", which failed after it was approved; request a new override.");
        s.db().update(
                        "UPDATE period_close_overrides SET status='USED',used_by=?,used_at=now(),closed_checks=?::jsonb WHERE tenant_id=? AND id=?",
                        a.id(),
                        s.encode(failing),
                        a.tenant(),
                        approved.get("id"));
        String approver = name(str(approved, "approved_by"));
        s.audit(
                a,
                "PERIOD_CLOSE_OVERRIDE_USED",
                "Period to " + end,
                "Closed although " + titles(failing) + " failed; requested by " + name(str(approved, "requested_by"))
                        + ", approved by " + approver + ": " + approved.get("reason"));
        return new Outcome(
                str(approved, "id"),
                " · closed with an override approved by " + approver + " (" + titles(failing) + ")");
    }

    // ------------------------------------------------------------------ reads

    /** The check codes an APPROVED override of the period covers (empty when there is none). */
    static Set<String> approvedCodes(Store s, String tenant, LocalDate end) {
        var rows = s.list(
                "SELECT failing_checks::text AS failing_checks FROM period_close_overrides WHERE tenant_id=? AND in_company(period_close_overrides.company_id) AND period_end=? AND status='APPROVED'",
                tenant,
                end);
        return rows.isEmpty() ? Set.of() : codesOf(s, rows.getFirst().get("failing_checks"));
    }

    /** The latest override of the period (any status) for the checklist, or null. */
    static Map<String, Object> latest(Store s, Actor a, LocalDate end) {
        var rows = s.list("""
                SELECT o.id,o.period_end::text AS period_end,o.reason,o.failing_checks::text AS failing_checks,o.status,
                       o.requested_by,ru.name AS requested_by_name,o.requested_at,
                       o.approved_by,au.name AS approved_by_name,o.approved_at,
                       uu.name AS used_by_name,o.used_at,o.closed_checks::text AS closed_checks,o.cancelled_at
                FROM period_close_overrides o
                LEFT JOIN users ru ON ru.id=o.requested_by
                LEFT JOIN users au ON au.id=o.approved_by
                LEFT JOIN users uu ON uu.id=o.used_by
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.period_end=?
                ORDER BY o.requested_at DESC,o.id DESC LIMIT 1""", a.tenant(), end);
        if (rows.isEmpty()) return null;
        var o = new LinkedHashMap<String, Object>(rows.getFirst());
        o.put("failing_checks", list(s, o.get("failing_checks")));
        o.put("closed_checks", o.get("closed_checks") == null ? null : list(s, o.get("closed_checks")));
        o.put(
                "can_approve",
                "REQUESTED".equals(o.get("status"))
                        && approvers(str(o, "requested_by")).mayApprove(a));
        return o;
    }

    // ------------------------------------------------------------------ helpers

    private ErrorResponseException refused(LocalDate end, List<Map<String, Object>> failing, String next) {
        var reasons = failing.stream()
                .map(f -> f.get("title") + ": " + f.get("detail"))
                .toList();
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "The period ending " + end + " cannot be closed while a blocking check fails: "
                        + String.join("; ", reasons) + ". " + next);
        problem.setProperty("reasons", reasons);
        problem.setProperty("failingChecks", failing);
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    private String name(String user) {
        var rows = s.list("SELECT name FROM users WHERE id=?", user);
        return rows.isEmpty() ? "an unknown user" : str(rows.getFirst(), "name");
    }

    private Set<String> codes(Object stored) {
        return codesOf(s, stored);
    }

    private List<Map<String, Object>> checks(Object stored) {
        return list(s, stored);
    }

    private static Set<String> codesOf(Store s, Object stored) {
        var out = new LinkedHashSet<String>();
        for (var c : list(s, stored)) out.add(str(c, "code"));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Store s, Object stored) {
        if (stored == null) return List.of();
        return (List<Map<String, Object>>)
                s.decode("{\"items\":" + stored + "}").get("items");
    }

    private static String titles(List<Map<String, Object>> checks) {
        var names = checks.stream().map(c -> str(c, "title")).toList();
        return names.isEmpty() ? "no check" : String.join(", ", names);
    }
}
