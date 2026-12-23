package lk.dexlanka.erp.backdating;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

/**
 * MB-27h commands: the workspace's backdating window (ADMIN) and the approval requests. A FINANCE, SALES or ADMIN user
 * asks to post one backdated document with a reason; a FINANCE user or an administrator other than the requester
 * approves or rejects it; the requester may cancel it while it is open. The posting itself uses the approval through
 * {@link BackdatingControl#authorise}. Every step is idempotent, tenant-scoped, runs under the tenant lock and is
 * audited.
 */
@Service
public class BackdatingService {
    private final Store s;
    private final BackdatingControl control;
    private final BackdatingQuery query;

    BackdatingService(Store s, BackdatingControl control, BackdatingQuery query) {
        this.s = s;
        this.control = control;
        this.query = query;
    }

    /** ADMIN: turns the control on or off and sets the window. */
    @Transactional
    public Map<String, Object> settings(Actor a, BackdatingCommands.Settings c, String key) {
        a.allow();
        return s.once(a, key, "backdating-settings:" + a.id(), c, () -> {
            var before = control.window(a.tenant());
            boolean stored = !s.list("SELECT 1 FROM backdating_settings WHERE tenant_id=?", a.tenant())
                    .isEmpty();
            s.db().update("""
                            INSERT INTO backdating_settings(tenant_id,enabled,window_days,updated_by,updated_at) VALUES(?,?,?,?,now())
                            ON CONFLICT (tenant_id) DO UPDATE
                            SET enabled=EXCLUDED.enabled,window_days=EXCLUDED.window_days,updated_by=EXCLUDED.updated_by,
                                updated_at=now()""", a.tenant(), c.enabled(), c.windowDays(), a.id());
            var after = control.window(a.tenant());
            s.audit(
                    a,
                    "BACKDATING_WINDOW_UPDATED",
                    "Backdating window",
                    after.enabled()
                            ? "Postings dated before today minus " + after.days()
                                    + (after.days() == 1 ? " day" : " days") + " (now before " + after.start()
                                    + ") need an approved backdating request"
                            : "Backdating control switched off: postings in open periods need no backdating approval",
                    "BACKDATING_SETTINGS",
                    a.tenant(),
                    stored ? Store.values("enabled", before.enabled(), "window_days", before.days()) : null,
                    Store.values("enabled", after.enabled(), "window_days", after.days()));
            return query.settings(a);
        });
    }

    /** Asks for an approval to post one backdated document (FINANCE, SALES and ADMIN). */
    @Transactional
    public Map<String, Object> request(Actor a, BackdatingCommands.Request c, String key) {
        a.allow(BackdatingControl.REQUESTERS);
        var type = BackdatingDocument.valueOf(c.documentType());
        LocalDate date = date(c.postingDate());
        String subject = c.subjectId() == null || c.subjectId().isBlank()
                ? null
                : c.subjectId().strip();
        String reason = c.reason().strip();
        if (reason.codePointCount(0, reason.length()) < 5)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a reason of at least five characters");
        type.requireRequester(a);
        if (type.batch() && subject != null)
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "A bulk write-off request cannot name a single subject");
        var scope = query.scope(a, true);
        scope.requireModule(type);
        String label = subject == null ? null : type.requireSubject(s, a, subject, scope.warehouses());
        return s.once(a, key, "backdating-request:" + a.id(), c, () -> {
            var w = control.window(a.tenant());
            require(
                    w.enabled(),
                    "The backdating control is switched off; postings in open periods need no backdating approval");
            require(
                    date.isBefore(w.start()),
                    "No approval is needed for a posting dated " + date + ": the backdating window starts on "
                            + w.start());
            s.openPeriod(a, date);
            var open = s.list("""
                    SELECT status FROM backdating_approvals
                    WHERE tenant_id=? AND source='REQUEST' AND status IN ('REQUESTED','APPROVED') AND requested_by=?
                      AND document_type=? AND COALESCE(subject_id,'')=? AND posting_date=?""", a.tenant(), a.id(), type.name(), subject == null ? "" : subject, date);
            require(
                    open.isEmpty(),
                    "You already have a backdating request for this " + type.label() + " dated " + date + " ("
                            + (open.isEmpty()
                                    ? ""
                                    : str(open.getFirst(), "status").toLowerCase(java.util.Locale.ROOT))
                            + ")");
            String id = Store.id();
            s.db().update("""
                            INSERT INTO backdating_approvals(id,tenant_id,document_type,subject_id,subject_label,posting_date,window_start,
                                window_days,reason,source,status,requested_by)
                            VALUES(?,?,?,?,?,?,?,?,?,'REQUEST','REQUESTED',?)""", id, a.tenant(), type.name(), subject, label, date, w.start(), w.days(), reason, a.id());
            s.audit(
                    a,
                    "BACKDATING_REQUESTED",
                    reference(type, label, date),
                    BackdatingControl.capitalized(type) + " dated " + date + " (window starts on " + w.start() + "): "
                            + reason,
                    "BACKDATING_APPROVAL",
                    id);
            return query.request(a, id);
        });
    }

    /** FINANCE or ADMIN, never the requester: approves a REQUESTED request. */
    @Transactional
    public Map<String, Object> approve(Actor a, String id, String key) {
        a.allow(BackdatingControl.APPROVERS.toArray(String[]::new));
        var r = locked(a, id);
        return s.once(a, key, "backdating-approve:" + a.id() + ":" + id, Map.of(), () -> {
            require("REQUESTED".equals(r.get("status")), "Only a requested backdating approval can be approved");
            independent(a, r);
            LocalDate date = LocalDate.parse(String.valueOf(r.get("posting_date")));
            s.openPeriod(a, date);
            s.db().update(
                            "UPDATE backdating_approvals SET status='APPROVED',approved_by=?,approved_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            var type = BackdatingDocument.valueOf(str(r, "document_type"));
            s.audit(
                    a,
                    "BACKDATING_APPROVED",
                    reference(type, (String) r.get("subject_label"), date),
                    BackdatingControl.capitalized(type) + " dated " + date + " approved; requested by "
                            + query.name(a, str(r, "requested_by")) + ": " + r.get("reason"),
                    "BACKDATING_APPROVAL",
                    id);
            return query.request(a, id);
        });
    }

    /** FINANCE or ADMIN, never the requester: rejects a REQUESTED request with a reason. */
    @Transactional
    public Map<String, Object> reject(Actor a, String id, BackdatingCommands.Reject c, String key) {
        a.allow(BackdatingControl.APPROVERS.toArray(String[]::new));
        String reason = c.reason().strip();
        if (reason.codePointCount(0, reason.length()) < 5)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a reason of at least five characters");
        var r = locked(a, id);
        return s.once(a, key, "backdating-reject:" + a.id() + ":" + id, c, () -> {
            require("REQUESTED".equals(r.get("status")), "Only a requested backdating approval can be rejected");
            independent(a, r);
            s.db().update(
                            "UPDATE backdating_approvals SET status='REJECTED',rejected_by=?,rejected_at=now(),rejected_reason=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            reason,
                            a.tenant(),
                            id);
            var type = BackdatingDocument.valueOf(str(r, "document_type"));
            LocalDate date = LocalDate.parse(String.valueOf(r.get("posting_date")));
            s.audit(
                    a,
                    "BACKDATING_REJECTED",
                    reference(type, (String) r.get("subject_label"), date),
                    BackdatingControl.capitalized(type) + " dated " + date + " rejected (requested by "
                            + query.name(a, str(r, "requested_by")) + "): " + reason,
                    "BACKDATING_APPROVAL",
                    id);
            return query.request(a, id);
        });
    }

    /** The requester withdraws an open (REQUESTED or APPROVED, not yet used) request. */
    @Transactional
    public Map<String, Object> cancel(Actor a, String id, String key) {
        a.allow(BackdatingControl.REQUESTERS);
        var r = locked(a, id);
        return s.once(a, key, "backdating-cancel:" + a.id() + ":" + id, Map.of(), () -> {
            require(a.id().equals(r.get("requested_by")), "Only the person who asked for this approval can cancel it");
            require(
                    "REQUESTED".equals(r.get("status")) || "APPROVED".equals(r.get("status")),
                    "This backdating request is " + str(r, "status").toLowerCase(java.util.Locale.ROOT)
                            + "; only an open request can be cancelled");
            s.db().update(
                            "UPDATE backdating_approvals SET status='CANCELLED',cancelled_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            id);
            var type = BackdatingDocument.valueOf(str(r, "document_type"));
            LocalDate date = LocalDate.parse(String.valueOf(r.get("posting_date")));
            s.audit(
                    a,
                    "BACKDATING_CANCELLED",
                    reference(type, (String) r.get("subject_label"), date),
                    BackdatingControl.capitalized(type) + " dated " + date + " withdrawn by the requester",
                    "BACKDATING_APPROVAL",
                    id);
            return query.request(a, id);
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> locked(Actor a, String id) {
        // The tenant lock serializes changes. Check visibility before replay, even if access has changed.
        return query.scope(a, true).one("SELECT * FROM visible WHERE id=?", id);
    }

    /** 409 {@value BackdatingControl#SELF_APPROVAL} when the approver asked for the approval themselves. */
    private static void independent(Actor a, Map<String, Object> r) {
        if (!a.id().equals(r.get("requested_by"))) return;
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "A different finance user or administrator must decide on this backdating request; you asked for it");
        problem.setProperty("code", BackdatingControl.SELF_APPROVAL);
        throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    private static String reference(BackdatingDocument type, String label, LocalDate date) {
        return (label == null ? BackdatingControl.capitalized(type) : label) + " · " + date;
    }

    private static LocalDate date(String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid posting date (yyyy-MM-dd)");
        }
    }
}
