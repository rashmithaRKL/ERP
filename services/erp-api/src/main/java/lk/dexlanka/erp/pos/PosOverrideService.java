package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Supervisor overrides (V84). A manager (ADMIN or SALES with a PIN set) approves one action on one register, bound to
 * its subject and amount, by entering their PIN at the till. The PIN (6 to 12 digits) is stored only as a bcrypt hash;
 * it never enters a log, an audit row, an idempotency record or a response. Wrong PINs count against the approver
 * ({@link PinAttempts}: 5 per 15 minutes per requester, then 429; V99: also 20 per approver across requesters, kept in
 * the database and written as security events). An approver who cannot approve (unknown, inactive, another role, no
 * PIN) gets the same 403 as a wrong PIN, after a bcrypt comparison of the same cost, and nothing is counted against
 * them. When the register requires a second person, an approver cannot approve their own request. A grant is valid
 * for {@value #VALID_MINUTES} minutes and is consumed once, by the command that needs exactly that action, subject and
 * amount (requested by the same user, V99: in the session it was granted in).
 */
@Service
public class PosOverrideService {
    static final int VALID_MINUTES = 15;

    /** One override a command needs: the action, what it applies to and the amount it authorizes. */
    record Requirement(String action, String subject, BigDecimal amount, String reason) {
        Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("action", action);
            m.put("subject", subject);
            m.put("amount", cents(amount));
            m.put("reason", reason);
            return m;
        }
    }

    private final Store s;
    private final PosAccess access;
    private final PasswordEncoder passwords;
    private final PinAttempts attempts;
    /** Compared against when the approver cannot approve, so the refusal takes as long as a wrong PIN. */
    private final String unusableHash;

    PosOverrideService(Store s, PosAccess access, PasswordEncoder passwords, PinAttempts attempts) {
        this.s = s;
        this.access = access;
        this.passwords = passwords;
        this.attempts = attempts;
        this.unusableHash = passwords.encode("no-approver-" + id());
    }

    static BigDecimal cents(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    /** Sets the signed-in manager's own supervisor PIN (replacing any earlier one). */
    @Transactional
    public Map<String, Object> setPin(Actor a, PosCommands.Pin c, String key) {
        a.allow(PosAccess.MANAGERS);
        require(
                !c.pin().chars().allMatch(ch -> ch == c.pin().charAt(0)),
                "Choose a PIN that is not one repeated digit");
        require(
                !"0123456789".contains(c.pin()) && !"9876543210".contains(c.pin()),
                "Choose a PIN that is not a sequence");
        // The idempotency body is a constant: the PIN must not reach the stored payload hash.
        return s.once(a, key, "pos-pin:" + a.id(), Map.of("pin", "set"), () -> {
            s.db().update("""
                            INSERT INTO pos_manager_pins(tenant_id,user_id,pin_hash) VALUES(?,?,?)
                            ON CONFLICT (tenant_id,user_id) DO UPDATE SET pin_hash=EXCLUDED.pin_hash,set_at=now()""", a.tenant(), a.id(), passwords.encode(c.pin()));
            attempts.clear(a.tenant(), a.id());
            s.audit(a, "POS_PIN_SET", a.email(), "Supervisor PIN set", "USER", a.id());
            return Map.of("pinSet", true);
        });
    }

    /** Managers who can approve on the register (a PIN set, active), without the requester when a second person is required. */
    @Transactional(readOnly = true)
    public Map<String, Object> approvers(Actor a, String registerId) {
        a.allow(PosAccess.TILL);
        var register = access.register(a, registerId, false);
        boolean second = Boolean.TRUE.equals(register.get("second_person_override"));
        var rows = s.list("""
                SELECT u.id,u.name,u.role FROM pos_manager_pins p JOIN users u ON u.id=p.user_id AND u.tenant_id=p.tenant_id
                WHERE p.tenant_id=? AND u.active AND u.role IN ('ADMIN','SALES') ORDER BY u.name,u.id""", a.tenant());
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows) if (!(second && a.id().equals(r.get("id")))) out.add(r);
        return Map.of("items", out, "secondPerson", second, "pinSet", hasPin(a));
    }

    boolean hasPin(Actor a) {
        return !s.list("SELECT 1 FROM pos_manager_pins WHERE tenant_id=? AND user_id=?", a.tenant(), a.id())
                .isEmpty();
    }

    /** Grants an override after checking the approver's PIN. */
    @Transactional
    public Map<String, Object> grant(Actor a, PosCommands.OverrideRequest c, String key) {
        a.allow(PosAccess.TILL);
        // The PIN is left out of the idempotency body (its hash would expose a six-digit PIN to a brute force).
        var body = new LinkedHashMap<String, Object>();
        body.put("registerId", c.registerId());
        body.put("action", c.action());
        body.put("subject", c.subject());
        body.put("amount", cents(c.amount()));
        body.put("approverId", c.approverId());
        return s.once(a, key, "pos-override", body, () -> {
            var register = access.sellingRegister(a, c.registerId(), false);
            var approverRows = s.list(
                    "SELECT u.id,u.name,u.email,u.role,u.active,p.pin_hash FROM users u LEFT JOIN pos_manager_pins p ON p.tenant_id=u.tenant_id AND p.user_id=u.id WHERE u.tenant_id=? AND u.id=?",
                    a.tenant(),
                    c.approverId());
            var approver = approverRows.isEmpty() ? null : approverRows.getFirst();
            boolean eligible = approver != null
                    && Boolean.TRUE.equals(approver.get("active"))
                    && List.of("ADMIN", "SALES").contains(str(approver, "role"))
                    && approver.get("pin_hash") != null;
            // Someone who cannot approve is refused like a wrong PIN, as slowly, and nothing is counted against them.
            if (!eligible) {
                passwords.matches(c.pin(), unusableHash);
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "The supervisor PIN was not accepted");
            }
            attempts.check(a.tenant(), c.approverId(), a.id());
            if (!passwords.matches(c.pin(), str(approver, "pin_hash"))) {
                attempts.failed(a, approver, register, c.action());
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "The supervisor PIN was not accepted");
            }
            attempts.succeeded(a.tenant(), c.approverId(), a.id());
            require(
                    !(Boolean.TRUE.equals(register.get("second_person_override")) && a.id().equals(c.approverId())),
                    "This register needs a second person: another manager must approve");
            var open = s.list(
                    "SELECT id FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                    a.tenant(),
                    c.registerId());
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_overrides(id,tenant_id,register_id,session_id,action,subject,amount,requested_by,
                                                      approved_by,expires_at)
                            VALUES(?,?,?,?,?,?,?,?,?,now()+make_interval(mins=>?))""",
                            id,
                            a.tenant(),
                            c.registerId(),
                            open.isEmpty() ? null : open.getFirst().get("id"),
                            c.action(),
                            c.subject(),
                            cents(c.amount()),
                            a.id(),
                            c.approverId(),
                            VALID_MINUTES);
            s.audit(
                    a,
                    "POS_OVERRIDE_GRANTED",
                    str(register, "code"),
                    label(c.action()) + " · " + c.subject() + " · Rs. "
                            + cents(c.amount()).toPlainString() + " approved by " + approver.get("name"),
                    "POS_OVERRIDE",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("action", c.action());
            out.put("subject", c.subject());
            out.put("amount", cents(c.amount()));
            out.put("approvedBy", approver.get("name"));
            out.put("validMinutes", VALID_MINUTES);
            return out;
        });
    }

    /**
     * ADMIN only (V99): clears the approver's wrong supervisor PINs, lifting a lockout before its window ends. Audited
     * as {@code POS_PIN_UNLOCKED}; 404 for a user outside the workspace.
     */
    @Transactional
    public Map<String, Object> unlock(Actor a, String approverId, String key) {
        a.allow();
        return s.once(a, key, "pos-pin-unlock:" + approverId, Map.of("approverId", approverId), () -> {
            var rows = s.list("SELECT id,name,email FROM users WHERE tenant_id=? AND id=?", a.tenant(), approverId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
            var user = rows.getFirst();
            int cleared = attempts.clear(a.tenant(), approverId);
            s.audit(
                    a,
                    "POS_PIN_UNLOCKED",
                    str(user, "email"),
                    "Supervisor PIN failures cleared for " + user.get("name") + " (" + cleared + " in the last "
                            + PinAttempts.WINDOW_MINUTES + " min)",
                    "USER",
                    approverId);
            return Map.of("approverId", approverId, "cleared", cleared);
        });
    }

    /**
     * Consumes, inside the caller's command, one granted override for each requirement (same register, requester and
     * session (V99), same action, subject and amount to the cent, not expired). 409 with {@code code}
     * OVERRIDE_REQUIRED listing what is still missing. Returns the ids used.
     */
    List<String> consume(
            Actor a,
            String registerId,
            String sessionId,
            List<String> provided,
            List<Requirement> required,
            String reference) {
        if (required.isEmpty()) return List.of();
        var candidates = new ArrayList<Map<String, Object>>();
        if (provided != null && !provided.isEmpty())
            candidates.addAll(s.list(
                    """
                    SELECT * FROM pos_overrides WHERE tenant_id=? AND id = ANY(?::text[]) AND register_id=? AND requested_by=?
                      AND session_id=? AND status='GRANTED' AND expires_at>now() ORDER BY granted_at,id FOR UPDATE""",
                    a.tenant(),
                    new org.springframework.jdbc.support.SqlArrayValue("text", provided.toArray(String[]::new)),
                    registerId,
                    a.id(),
                    sessionId));
        var used = new HashSet<String>();
        var ids = new ArrayList<String>();
        var missing = new ArrayList<Requirement>();
        for (var r : required) {
            Map<String, Object> match = null;
            for (var o : candidates) {
                if (used.contains(str(o, "id"))) continue;
                if (str(o, "action").equals(r.action())
                        && str(o, "subject").equals(r.subject())
                        && cents(dec(o.get("amount"))).compareTo(cents(r.amount())) == 0) {
                    match = o;
                    break;
                }
            }
            if (match == null) missing.add(r);
            else {
                used.add(str(match, "id"));
                ids.add(str(match, "id"));
            }
        }
        if (!missing.isEmpty()) throw required(missing);
        for (String id : ids)
            s.db().update(
                            "UPDATE pos_overrides SET status='USED',used_reference=?,used_at=now() WHERE tenant_id=? AND id=?",
                            reference,
                            a.tenant(),
                            id);
        return ids;
    }

    /**
     * 409 OVERRIDE_REQUIRED: {@code overrides} lists every missing approval; V99: {@code action}, {@code subject} and
     * {@code amount} repeat the first one at the top level (what the till requests an approval for).
     */
    static ErrorResponseException required(List<Requirement> missing) {
        var first = missing.getFirst();
        var problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "A supervisor override is required: " + first.reason()
                        + (missing.size() > 1 ? " (and " + (missing.size() - 1) + " more)" : ""));
        problem.setProperty("code", "OVERRIDE_REQUIRED");
        problem.setProperty("action", first.action());
        problem.setProperty("subject", first.subject());
        problem.setProperty("amount", cents(first.amount()));
        problem.setProperty(
                "overrides", missing.stream().map(Requirement::toMap).toList());
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    static String label(String action) {
        return switch (action) {
            case "DISCOUNT" -> "Discount above the limit";
            case "PRICE_OVERRIDE" -> "Price override";
            case "VOID_SALE" -> "Post-void";
            case "RETURN_NO_RECEIPT" -> "Return without a receipt";
            case "RETURN_WITH_RECEIPT" -> "Cashier receipt correction";
            case "CANCEL_PICKUP" -> "Cancel pickup order";
            case "CASH_OUT" -> "Cash out above the limit";
            case "VOID_LINE" -> "Void above the limit";
            case "NO_SALE" -> "No-sale";
            case "REFUND_TENDER_CHANGE" -> "Cash refund above the cash taken";
            case "COD_REMITTANCE" -> "Courier fee or remittance variance";
            default -> action;
        };
    }
}
