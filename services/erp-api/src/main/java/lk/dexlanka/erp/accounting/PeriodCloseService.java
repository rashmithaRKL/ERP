package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lk.dexlanka.erp.admin.AdminCommands;
import lk.dexlanka.erp.admin.PeriodService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Period-close checklist commands (V28): the sign-off task list (ADMIN), ticking and unticking tasks for a period
 * (FINANCE and ADMIN; who and when are recorded, with an optional note) and closing a period from its checklist.
 *
 * <p>Closing from the checklist recomputes every check inside the command (after the tenant lock), is refused with HTTP
 * 409 and the list of reasons while a check is BLOCKING or a required task is open, then records the tasks still open,
 * calls the existing {@link PeriodService#close} (its rules and its {@code PERIOD_CLOSED} audit are unchanged; it joins
 * this transaction with an idempotency key derived from this command's key) and keeps what the checklist showed in
 * {@code period_closings}. Once a closed period covers its end date, the checklist's sign-offs are frozen (a database
 * trigger repeats the rule); reopening the period through the existing path makes them editable again.
 *
 * <p>EP-1c: BLOCKING checks covered by an APPROVED {@link PeriodCloseOverrides close override} no longer refuse the
 * close (required tasks still do); the closing record names the override used ({@code override_id}).
 */
@Service
public class PeriodCloseService {
    private final Store s;
    private final PeriodCloseQuery query;
    private final PeriodService periods;

    PeriodCloseService(Store s, PeriodCloseQuery query, PeriodService periods) {
        this.s = s;
        this.query = query;
        this.periods = periods;
    }

    // ------------------------------------------------------------------ task list (ADMIN)

    @Transactional
    public Map<String, Object> createTask(Actor a, PeriodCloseCommands.Task c, String key) {
        a.allow();
        return s.once(a, key, "close-task-create", c, () -> {
            String label = c.label().strip();
            unique(a, label, null);
            String id = Store.id();
            s.db().update(
                            """
                            INSERT INTO period_close_tasks(id,tenant_id,label,description,required,position,active,created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            label,
                            text(c.description()),
                            c.required(),
                            c.position() == null ? 100 : c.position(),
                            c.active() == null || c.active(),
                            a.id(),
                            a.id());
            s.audit(a, "PERIOD_CLOSE_TASK_ADDED", label, (c.required() ? "Required" : "Optional") + " close task");
            return Map.of("id", id, "label", label);
        });
    }

    @Transactional
    public Map<String, Object> updateTask(Actor a, String id, PeriodCloseCommands.Task c, String key) {
        a.allow();
        return s.once(a, key, "close-task-update:" + id, c, () -> {
            var task = s.one("SELECT * FROM period_close_tasks WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            String label = c.label().strip();
            unique(a, label, id);
            boolean active = c.active() == null || c.active();
            s.db().update(
                            """
                            UPDATE period_close_tasks SET label=?,description=?,required=?,position=?,active=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            label,
                            text(c.description()),
                            c.required(),
                            c.position() == null ? task.get("position") : c.position(),
                            active,
                            a.id(),
                            a.tenant(),
                            id);
            var changes = new StringBuilder(c.required() ? "Required" : "Optional");
            if (!label.equals(task.get("label")))
                changes.append(" · renamed from \"").append(task.get("label")).append('"');
            if (active != Boolean.TRUE.equals(task.get("active")))
                changes.append(active ? " · reactivated" : " · retired");
            s.audit(a, "PERIOD_CLOSE_TASK_UPDATED", label, changes.toString());
            return Map.of("id", id, "label", label, "active", active);
        });
    }

    private void unique(Actor a, String label, String except) {
        require(
                s.list(
                                "SELECT 1 FROM period_close_tasks WHERE tenant_id=? AND lower(btrim(label))=lower(?) AND id IS DISTINCT FROM ?",
                                a.tenant(),
                                label,
                                except)
                        .isEmpty(),
                "A close task named \"" + label + "\" already exists");
    }

    // ------------------------------------------------------------------ sign-off (FINANCE and ADMIN)

    /**
     * Ticks or unticks a task for the period ending {@code end}. Ticking records who and when (a task ticked again keeps
     * its first tick and takes the new note); unticking clears them. Refused once a closed period covers the end date.
     */
    @Transactional
    public Map<String, Object> signOff(Actor a, String end, String taskId, PeriodCloseCommands.SignOff c, String key) {
        a.allow(FINANCE);
        LocalDate e = AccountingRules.date(end, "period end date");
        return s.once(a, key, "close-signoff:" + e + ":" + taskId, c, () -> {
            var task = s.one("SELECT * FROM period_close_tasks WHERE tenant_id=? AND id=?", a.tenant(), taskId);
            var period = query.period(a, e);
            require(!period.closed(), "The period ending " + e + " is closed; its checklist can no longer change");
            var existing = s.list(
                    "SELECT * FROM period_close_signoffs WHERE tenant_id=? AND in_company(period_close_signoffs.company_id) AND period_end=? AND task_id=? FOR UPDATE",
                    a.tenant(),
                    e,
                    taskId);
            require(
                    Boolean.TRUE.equals(task.get("active")) || !existing.isEmpty(),
                    "Close task \"" + task.get("label") + "\" is retired");
            boolean done = c.done();
            String note = text(c.note());
            if (existing.isEmpty())
                s.db().update(
                                """
                                INSERT INTO period_close_signoffs(id,tenant_id,period_end,task_id,label,required,done,note,done_by,done_at,updated_by)
                                VALUES(?,?,?,?,?,?,?,?,?,CASE WHEN ? THEN now() END,?)""",
                                Store.id(),
                                a.tenant(),
                                e,
                                taskId,
                                task.get("label"),
                                task.get("required"),
                                done,
                                note,
                                done ? a.id() : null,
                                done,
                                a.id());
            else {
                var row = existing.getFirst();
                boolean was = Boolean.TRUE.equals(row.get("done"));
                s.db().update(
                                """
                                UPDATE period_close_signoffs SET label=?,required=?,done=?,note=?,
                                    done_by=CASE WHEN ? THEN COALESCE(CASE WHEN ? THEN done_by END,?) END,
                                    done_at=CASE WHEN ? THEN COALESCE(CASE WHEN ? THEN done_at END,now()) END,
                                    updated_by=?,updated_at=now()
                                WHERE tenant_id=? AND id=?""",
                                task.get("label"),
                                task.get("required"),
                                done,
                                note,
                                done,
                                was,
                                a.id(),
                                done,
                                was,
                                a.id(),
                                a.tenant(),
                                row.get("id"));
            }
            String detail = task.get("label") + (note.isEmpty() ? "" : " · " + note);
            if (done) s.audit(a, "PERIOD_CLOSE_TASK_SIGNED_OFF", "Period to " + e, detail);
            else s.audit(a, "PERIOD_CLOSE_TASK_WITHDRAWN", "Period to " + e, detail);
            var out = new LinkedHashMap<String, Object>();
            out.put("periodEnd", e.toString());
            out.put("taskId", taskId);
            out.put("done", done);
            return out;
        });
    }

    // ------------------------------------------------------------------ close from the checklist

    /**
     * Closes the period ending {@code end} from its checklist: 409 with {@code reasons} while any check is BLOCKING or a
     * required task is open; otherwise the open tasks are recorded as not signed off, the period is closed through
     * {@link PeriodService#close} and the checklist is kept as the closing record.
     */
    @Transactional
    public Map<String, Object> close(Actor a, String end, PeriodCloseCommands.Close c, String key) {
        a.allow(FINANCE);
        LocalDate e = AccountingRules.date(end, "period end date");
        return s.once(a, key, "close-checklist:" + e, c, () -> {
            var checklist = query.compute(a, e);
            // EP-1c: blocking checks covered by an approved override no longer refuse the close (the gate in
            // PeriodService.close checks the override again and marks it used).
            var reasons = checklist.reasonsWaiving(PeriodCloseOverrides.approvedCodes(s, a.tenant(), e));
            if (!reasons.isEmpty()) {
                var problem = ProblemDetail.forStatusAndDetail(
                        HttpStatus.CONFLICT,
                        "The period ending " + e + " cannot be closed yet: " + String.join("; ", reasons));
                problem.setProperty("reasons", reasons);
                throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
            }
            // Tasks nobody signed off are recorded as such, before the period freezes the checklist.
            s.db().update("""
                            INSERT INTO period_close_signoffs(id,tenant_id,period_end,task_id,label,required,done,updated_by)
                            SELECT gen_random_uuid()::text,t.tenant_id,?,t.id,t.label,t.required,false,?
                            FROM period_close_tasks t
                            WHERE t.tenant_id=? AND t.active
                              AND NOT EXISTS (SELECT 1 FROM period_close_signoffs o
                                              WHERE o.tenant_id=t.tenant_id AND in_company(o.company_id) AND o.period_end=? AND o.task_id=t.id)""", e, a.id(), a.tenant(), e);
            var closed = periods.close(a, new AdminCommands.ClosePeriod(e.toString()), nested(key));
            String overrideId = closed.get("overrideId") == null ? null : str(closed, "overrideId");
            long warnings = checklist.count(PeriodCloseQuery.WARNING);
            long done = checklist.tasksDone();
            int total = checklist.tasks().size();
            String id = Store.id();
            s.db().update(
                            """
                            INSERT INTO period_closings(id,tenant_id,period_start,period_end,checks,warnings,tasks_done,tasks_total,note,closed_by,override_id)
                            VALUES(?,?,?,?,?::jsonb,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            checklist.period().start(),
                            e,
                            s.encode(checklist.checks()),
                            warnings,
                            done,
                            total,
                            text(c.note()),
                            a.id(),
                            overrideId);
            var warned = checklist.checks().stream()
                    .filter(x -> PeriodCloseQuery.WARNING.equals(x.get("status")))
                    .map(x -> str(x, "title").toLowerCase(java.util.Locale.ROOT))
                    .toList();
            s.audit(
                    a,
                    "PERIOD_CLOSED_FROM_CHECKLIST",
                    "Period to " + e,
                    "Closed from the checklist: " + checklist.count(PeriodCloseQuery.OK) + " checks OK, " + warnings
                            + (warnings == 1 ? " warning" : " warnings")
                            + (warned.isEmpty() ? "" : " accepted (" + String.join(", ", warned) + ")") + "; " + done
                            + " of " + total + " tasks signed off"
                            + (overrideId == null ? "" : "; blocking checks overridden with an approved override")
                            + (text(c.note()).isEmpty() ? "" : " · " + text(c.note())));
            var out = new LinkedHashMap<String, Object>();
            out.put("endDate", e.toString());
            out.put("closed", true);
            out.put("closingId", id);
            out.put("warnings", warnings);
            if (overrideId != null) out.put("overrideId", overrideId);
            return out;
        });
    }

    /** The idempotency key of the nested period-close command: derived from this command's key, stable on retries. */
    static String nested(String key) {
        return "v28-close-" + UUID.nameUUIDFromBytes(String.valueOf(key).getBytes(StandardCharsets.UTF_8));
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }
}
