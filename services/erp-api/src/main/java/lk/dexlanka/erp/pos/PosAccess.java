package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Who may use which register (V84). POS managers are ADMIN and SALES (any register in their warehouse scope); a
 * CASHIER uses only the registers assigned to them; FINANCE reads reports and postings but never sells. A warehouse-scoped
 * user (V37) reaches only registers whose warehouse is in scope. A register the actor may not use answers 404, like
 * any other record outside the actor's reach.
 */
@Component
class PosAccess {
    /** Roles that sell at a till (ADMIN passes every {@link Actor#allow} check). */
    static final String[] TILL = {"SALES", "CASHIER"};
    /** Roles that set up registers, the price book and payment methods, and review sessions. */
    static final String[] MANAGERS = {"SALES"};
    /** Roles that read POS documents and reports (a CASHIER: own sessions and receipts only). */
    static final String[] READERS = {"SALES", "FINANCE", "CASHIER"};
    /** Roles that read every POS document and the reports. */
    static final String[] BACK_OFFICE = {"SALES", "FINANCE"};

    private final Store s;
    private final WarehouseScope scope;

    PosAccess(Store s, WarehouseScope scope) {
        this.s = s;
        this.scope = scope;
    }

    static boolean manager(Actor a) {
        return a.role().equals("ADMIN") || a.role().equals("SALES");
    }

    static boolean cashier(Actor a) {
        return a.role().equals("CASHIER");
    }

    /** The register if the actor may use it (404 otherwise); {@code lock} takes its row lock (the receipt counter). */
    Map<String, Object> register(Actor a, String registerId, boolean lock) {
        var rows = s.list(
                "SELECT r.*,w.name AS warehouse_name FROM pos_registers r JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id WHERE r.tenant_id=? AND r.id=?"
                        + (lock ? " FOR UPDATE OF r" : ""),
                a.tenant(),
                registerId);
        if (rows.isEmpty() || !mayUse(a, rows.getFirst()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Register not found");
        return rows.getFirst();
    }

    /** An active register the actor may sell on. */
    Map<String, Object> sellingRegister(Actor a, String registerId, boolean lock) {
        var r = register(a, registerId, lock);
        require(Boolean.TRUE.equals(r.get("active")), "Register " + r.get("code") + " is inactive");
        return r;
    }

    boolean mayUse(Actor a, Map<String, Object> register) {
        if (cashier(a)
                && s.list(
                                "SELECT 1 FROM pos_register_cashiers WHERE tenant_id=? AND register_id=? AND user_id=?",
                                a.tenant(),
                                register.get("id"),
                                a.id())
                        .isEmpty()) return false;
        var snapshot = scope.snapshot(a);
        return !snapshot.restricted() || snapshot.ids().contains(str(register, "warehouse_id"));
    }

    /** The session if the actor may see it: a cashier only their own; back office any session of a register in scope. */
    Map<String, Object> session(Actor a, String sessionId, boolean lock) {
        var rows = s.list(
                "SELECT * FROM pos_sessions WHERE tenant_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                a.tenant(),
                sessionId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found");
        var session = rows.getFirst();
        if (cashier(a) && !a.id().equals(session.get("cashier_id")))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found");
        register(a, str(session, "register_id"), false);
        return session;
    }

    static LocalDate businessDate(Map<String, Object> session) {
        return LocalDate.parse(str(session, "business_date"));
    }

    /** V101: the problem code of a session-bound command refused because its shift belongs to an earlier day. */
    static final String RECOVERY_REQUIRED = "SHIFT_RECOVERY_REQUIRED";

    /**
     * V101: refuses a session-bound command on a shift of an earlier business date with 409 {@value
     * #RECOVERY_REQUIRED}. The till keeps an unconfirmed completion and its cart on this code (the sale was not recorded:
     * a replay of a recorded one answers from its idempotency key before this check).
     */
    static void requireToday(Map<String, Object> session) {
        if (businessDate(session).equals(Store.today())) return;
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "This shift belongs to a different business date. Ask a POS manager to recover it before selling.");
        problem.setProperty("code", RECOVERY_REQUIRED);
        problem.setProperty("session_number", session.get("number"));
        problem.setProperty("business_date", str(session, "business_date"));
        throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    boolean recoveryPending(Actor a, String registerId) {
        return Boolean.TRUE.equals(s.db().queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM pos_sessions
                    WHERE tenant_id=? AND register_id=? AND status='REVIEW' AND recovery_reason IS NOT NULL
                )""", Boolean.class, a.tenant(), registerId));
    }

    /**
     * The OPEN session the actor sells in: their own session (a manager may also work a session they opened). Locks
     * the register row first, then the session (the completion lock order).
     */
    Map<String, Object> openSession(Actor a, String sessionId) {
        var probe = s.list("SELECT register_id FROM pos_sessions WHERE tenant_id=? AND id=?", a.tenant(), sessionId);
        if (probe.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found");
        sellingRegister(a, str(probe.getFirst(), "register_id"), true);
        var session = session(a, sessionId, true);
        require(str(session, "status").equals("OPEN"), "Session " + session.get("number") + " is not open");
        require(
                a.id().equals(session.get("cashier_id")),
                "Session " + session.get("number") + " belongs to another cashier; open your own session");
        requireToday(session);
        return session;
    }
}
