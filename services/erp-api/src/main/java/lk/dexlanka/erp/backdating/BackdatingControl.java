package lk.dexlanka.erp.backdating;

import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

/**
 * MB-27h, the posting side of the backdating window. A posting command calls {@link #authorise} (or, when its document
 * was approved by an independent second person, {@link #approvedWithDocument}) after the period lock and before it
 * posts: a date on or after the window start passes; an earlier one consumes the poster's own APPROVED request for
 * that document type, date and subject (marked USED with the document's number in the same transaction), or is refused
 * with 409 {@value #REQUIRED}. Nothing here opens a transaction: the caller holds the tenant lock ({@code Store.once}),
 * so two postings can never use one approval, and a refused command rolls back completely. The database trigger
 * {@code journal_entries_window_approval} refuses a journal entry the application did not authorise.
 */
@Component
public class BackdatingControl {
    /** The 409 code of a posting that needs an approval. */
    public static final String REQUIRED = "BACKDATING_APPROVAL_REQUIRED";
    /** The 409 code of an approval or rejection by the requester. */
    public static final String SELF_APPROVAL = "BACKDATING_SELF_APPROVAL";
    /** The window of a workspace provisioned after V102 and the suggested value when an administrator turns it on. */
    public static final int DEFAULT_WINDOW_DAYS = 30;

    public static final int MAX_WINDOW_DAYS = 366;
    /** Roles besides ADMIN that approve backdating (ADMIN always may), never their own request. */
    static final List<String> APPROVERS = List.of("FINANCE");
    /** Roles besides ADMIN that post covered documents and so may ask for an approval. */
    static final String[] REQUESTERS = {"FINANCE", "SALES"};

    private final Store s;

    private final WarehouseScope warehouses;

    BackdatingControl(Store s, WarehouseScope warehouses) {
        this.s = s;
        this.warehouses = warehouses;
    }

    /** A workspace's window: {@code start} is the first date that needs no approval (null while the control is off). */
    public record Window(boolean enabled, int days, LocalDate start) {
        boolean covers(LocalDate date) {
            return enabled && date.isBefore(start);
        }
    }

    /** The workspace's window today (Asia/Colombo); off without a settings row. */
    public Window window(String tenant) {
        var rows = s.list("SELECT enabled,window_days FROM backdating_settings WHERE tenant_id=?", tenant);
        if (rows.isEmpty()) return new Window(false, DEFAULT_WINDOW_DAYS, null);
        int days = ((Number) rows.getFirst().get("window_days")).intValue();
        boolean enabled = Boolean.TRUE.equals(rows.getFirst().get("enabled"));
        return new Window(enabled, days, enabled ? Store.today().minusDays(days) : null);
    }

    /** True for ADMIN and the approver roles (the self-approval ban is checked separately). */
    static boolean approverRole(Actor a) {
        return a.role().equals("ADMIN") || APPROVERS.contains(a.role());
    }

    /**
     * Lets {@code a} post a {@code type} document dated {@code date} about {@code subjectId} (null for a batch): nothing
     * to do inside the window; otherwise uses the poster's own APPROVED request (exact subject first, then one without a
     * subject, oldest approval first) and audits it against {@code reference}, the posted document's number. 409
     * {@value #REQUIRED} without one. Only the next matching entry may use the approval.
     */
    public void authorise(Actor a, BackdatingDocument type, String subjectId, LocalDate date, String reference) {
        if (type.batch()) throw new IllegalArgumentException("Use a batch approval only for bulk write-offs");
        var w = window(a.tenant());
        if (!w.covers(date)) return;
        permitJournal(consume(a, type, subjectId, date, reference, w), reference);
    }

    private String consume(
            Actor a, BackdatingDocument type, String subjectId, LocalDate date, String reference, Window w) {
        type.requireRequester(a);
        s.openPeriod(a, date);
        var rows = s.list("""
                SELECT * FROM backdating_approvals
                WHERE tenant_id=? AND status='APPROVED' AND requested_by=? AND document_type=? AND posting_date=?
                  AND (subject_id IS NULL OR subject_id=?)
                ORDER BY (subject_id IS NULL),approved_at,id
                LIMIT 1 FOR UPDATE""", a.tenant(), a.id(), type.name(), date, subjectId);
        if (rows.isEmpty()) throw required(a, type, subjectId, date, w);
        var approval = rows.getFirst();
        String id = str(approval, "id");
        s.db().update(
                        "UPDATE backdating_approvals SET status='USED',used_by=?,used_at=now(),used_reference=? WHERE tenant_id=? AND id=?",
                        a.id(),
                        cut(reference),
                        a.tenant(),
                        id);
        s.audit(
                a,
                "BACKDATING_APPROVAL_USED",
                cut(reference),
                capitalized(type) + " dated " + date + " posted before the window that starts on " + w.start()
                        + "; approved by " + name(a, str(approval, "approved_by")) + ": " + approval.get("reason"),
                "BACKDATING_APPROVAL",
                id);
        return id;
    }

    /**
     * A backdated document approved by an independent second person ({@code a}, who posts it) under its own approval
     * policy: when {@code a} is an approver role and not {@code requester} (the document's submitter), that approval
     * covers the backdating and is recorded as a USED approval ({@code source DOCUMENT_APPROVAL}); otherwise the
     * posting needs a request like any other ({@link #authorise}).
     */
    public void approvedWithDocument(
            Actor a, BackdatingDocument type, String subjectId, LocalDate date, String reference, String requester) {
        var w = window(a.tenant());
        if (!w.covers(date)) return;
        if (requester == null || requester.equals(a.id()) || !approverRole(a)) {
            authorise(a, type, subjectId, date, reference);
            return;
        }
        s.openPeriod(a, date);
        String id = Store.id();
        s.db().update(
                        """
                        INSERT INTO backdating_approvals(id,tenant_id,document_type,subject_id,subject_label,posting_date,window_start,
                            window_days,reason,source,status,requested_by,approved_by,approved_at,used_by,used_at,used_reference)
                        VALUES(?,?,?,?,?,?,?,?,?,'DOCUMENT_APPROVAL','USED',?,?,now(),?,now(),?)""",
                        id,
                        a.tenant(),
                        type.name(),
                        subjectId,
                        cut(reference),
                        date,
                        w.start(),
                        w.days(),
                        "Approved with " + type.label() + " " + cut(reference),
                        requester,
                        a.id(),
                        a.id(),
                        cut(reference));
        s.audit(
                a,
                "BACKDATING_APPROVED_WITH_DOCUMENT",
                cut(reference),
                capitalized(type) + " dated " + date + " posted before the window that starts on " + w.start()
                        + "; its independent approval covers the backdating (submitted by " + name(a, requester) + ")",
                "BACKDATING_APPROVAL",
                id);
        permitJournal(id, reference);
    }

    /** The database clears this transaction-local permission as soon as the journal is inserted. */
    private void permitJournal(String id, String reference) {
        s.one("""
             SELECT set_config('erp.backdating_id',?,true) AS approval,
                    set_config('erp.backdating_reference',?,true) AS reference
             """, id, reference);
    }

    /**
     * One bulk command may post several journals. Hold its grant only in this command and authorize each
     * member by its own reference. Do not consume anything if all members await independent approval.
     */
    public WriteOffBatch writeOffBatch(Actor a, BackdatingDocument type, LocalDate date, String batchReference) {
        if (!type.batch()) throw new IllegalArgumentException("Expected a write-off batch");
        return new WriteOffBatch(a, type, date, batchReference);
    }

    public final class WriteOffBatch {
        private final Actor actor;
        private final BackdatingDocument type;
        private final LocalDate date;
        private final String reference;
        private String approval;

        private WriteOffBatch(Actor actor, BackdatingDocument type, LocalDate date, String reference) {
            this.actor = actor;
            this.type = type;
            this.date = date;
            this.reference = reference;
        }

        public void authoriseMember(String number) {
            if (approval == null) {
                var w = window(actor.tenant());
                if (!w.covers(date)) return;
                approval = consume(actor, type, null, date, reference, w);
            }
            permitJournal(approval, number);
        }
    }

    private ErrorResponseException required(
            Actor a, BackdatingDocument type, String subjectId, LocalDate date, Window w) {
        var pending = s.list("""
                SELECT id FROM backdating_approvals
                WHERE tenant_id=? AND status='REQUESTED' AND requested_by=? AND document_type=? AND posting_date=?
                  AND (subject_id IS NULL OR subject_id=?)
                ORDER BY requested_at,id LIMIT 1""", a.tenant(), a.id(), type.name(), date, subjectId);
        String pendingId = pending.isEmpty() ? null : str(pending.getFirst(), "id");
        String detail = "This " + type.label() + " is dated " + date + ", before the backdating window that starts on "
                + w.start() + " (" + w.days() + (w.days() == 1 ? " day" : " days") + "). "
                + (pendingId == null
                        ? "Ask a finance user or an administrator other than you to approve a backdating request, then"
                                + " post again."
                        : "Your backdating request is waiting for a finance user or an administrator other than you;"
                                + " post again once it is approved.");
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        problem.setProperty("code", REQUIRED);
        problem.setProperty("documentType", type.name());
        problem.setProperty("subjectId", subjectId);
        problem.setProperty("subjectLabel", type.subjectLabel(s, a, subjectId, warehouses.snapshot(a)));
        problem.setProperty("postingDate", date.toString());
        problem.setProperty("windowStart", w.start().toString());
        problem.setProperty("windowDays", w.days());
        problem.setProperty("pendingRequestId", pendingId);
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    private String name(Actor a, String user) {
        if (user == null) return "an unknown user";
        var rows = s.list("SELECT name FROM users WHERE tenant_id=? AND id=?", a.tenant(), user);
        return rows.isEmpty() ? "an unknown user" : str(rows.getFirst(), "name");
    }

    static String capitalized(BackdatingDocument type) {
        String label = type.label();
        return Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

    private static String cut(String value) {
        if (value == null || value.isBlank()) return "—";
        return value.length() <= 200 ? value : value.substring(0, 200);
    }
}
