package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * EP-1b: the sign-in history ({@code security_events}): successful sign-ins, wrong passwords, wrong two-step codes,
 * account lockouts and attempts refused while locked; V97 adds activation links issued, used and refused, and addresses
 * blocked after repeated invalid links (a refused link that matches no account is recorded as an {@code UNKNOWN}
 * account); V99 adds supervisor PINs refused at a till and approvers locked out of approving. A row names the account as
 * it was entered, the client address
 * behind a trusted proxy, the user agent and the request's correlation id; never a password or code. Rows of a
 * workspace user's account carry its tenant, so that workspace's administrators can list them
 * ({@code admin.SecurityEventQuery}).
 *
 * <p>Written outside any business transaction (sign-in handlers run in the security filter chain, and a failed code
 * rolls the two-step transaction back), so an event is kept even when the attempt fails. A failure to record is logged
 * and never changes the answer to the sign-in.
 */
@Component
public class SecurityEvents {
    public static final String SIGN_IN_SUCCEEDED = "SIGN_IN_SUCCEEDED";
    public static final String SIGN_IN_FAILED = "SIGN_IN_FAILED";
    public static final String MFA_FAILED = "MFA_FAILED";
    public static final String ACCOUNT_LOCKED = "ACCOUNT_LOCKED";
    public static final String SIGN_IN_BLOCKED = "SIGN_IN_BLOCKED";
    /** V97: an operator issued an activation link for the account ({@link AccountActivation}). */
    public static final String ACTIVATION_ISSUED = "ACTIVATION_ISSUED";
    /** V97: the account holder set their password with an activation link. */
    public static final String ACTIVATION_SUCCEEDED = "ACTIVATION_SUCCEEDED";
    /** V97: an unknown, expired, used or revoked activation link, or one whose account is no longer eligible. */
    public static final String ACTIVATION_FAILED = "ACTIVATION_FAILED";
    /** V97: an address blocked after repeated invalid links; recorded once, when it reaches the limit ({@link ActivationAttemptLimit}). */
    public static final String ACTIVATION_BLOCKED = "ACTIVATION_BLOCKED";
    /** V99: a supervisor PIN was not accepted at a till; recorded for the approver's account ({@code pos.PinAttempts}). */
    public static final String POS_PIN_FAILED = "POS_PIN_FAILED";
    /** V99: an approver reached the wrong-PIN limit; recorded once, when the limit is reached. */
    public static final String POS_PIN_LOCKED = "POS_PIN_LOCKED";
    /** V129: a password reset link was sent to a person (unknown addresses are not recorded: nothing to own them). */
    public static final String PASSWORD_RESET_REQUESTED = "PASSWORD_RESET_REQUESTED";
    /** V129: a person set a new password with a reset link; every session of the person ended. */
    public static final String PASSWORD_RESET_SUCCEEDED = "PASSWORD_RESET_SUCCEEDED";
    /** V129: an unknown, expired, used or revoked password reset link. */
    public static final String PASSWORD_RESET_FAILED = "PASSWORD_RESET_FAILED";
    /** V129: an invitation was accepted (a new person, or an existing one who joined the workspace). */
    public static final String INVITATION_ACCEPTED = "INVITATION_ACCEPTED";
    /** V129: an unknown, expired, used or revoked invitation, or one for another address. */
    public static final String INVITATION_FAILED = "INVITATION_FAILED";
    /** V129: a person confirmed their e-mail address with a verification link. */
    public static final String EMAIL_VERIFIED = "EMAIL_VERIFIED";
    /** V129: a person signed one or all other sessions out from their device list. */
    public static final String SESSION_REVOKED = "SESSION_REVOKED";
    /** V129: a person switched the session to another workspace (recorded in the workspace entered). */
    public static final String WORKSPACE_SWITCHED = "WORKSPACE_SWITCHED";

    static final int ACCOUNT_MAX = 320;
    private static final Logger log = LoggerFactory.getLogger(SecurityEvents.class);

    private final Store s;
    private final WorkspaceLookup workspaces;

    SecurityEvents(Store s, WorkspaceLookup workspaces) {
        this.s = s;
        this.workspaces = workspaces;
    }

    /** Whose sign-in name {@code account} is: a workspace user, a platform operator or nobody. */
    record Owner(String kind, String tenant, String id, boolean active) {
        static final Owner UNKNOWN = new Owner("UNKNOWN", null, null, false);
    }

    /**
     * The sign-in name as stored: NFKC-normalised, trimmed, lower case (Java {@code Locale.ROOT}), at most {@value
     * #ACCOUNT_MAX} characters (null when blank). Security review 22 December 2026 (M1): this is the <b>only</b> folding
     * of an entered name. The account lookup ({@code SecurityConfig.users}), the lockout, the operator's address delay
     * and the operator host/network gate all compare this value with {@code lower(email)} of the stored address, and
     * never let the database fold the entered text: PostgreSQL's {@code lower()} follows the database's locale (it
     * may turn {@code İ} into {@code i}), so folding the input there could match the operator's row while every check
     * keyed on this value missed it.
     */
    public static String account(String entered) {
        if (entered == null || entered.isBlank()) return null;
        String a = Normalizer.normalize(entered, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
        if (a.isEmpty()) return null;
        return a.length() > ACCOUNT_MAX ? a.substring(0, ACCOUNT_MAX) : a;
    }

    Owner owner(String account) {
        // MB-1c: the name's workspace first, then the user under that workspace's context.
        String workspace = workspaces.ofAccount(account);
        List<Map<String, Object>> users = workspace == null
                ? List.of()
                : TenantContext.call(
                        workspace,
                        () -> s.list("SELECT id,tenant_id,active FROM users WHERE lower(email)=? LIMIT 1", account));
        if (!users.isEmpty()) {
            var u = users.getFirst();
            return new Owner(
                    "USER",
                    u.get("tenant_id").toString(),
                    u.get("id").toString(),
                    Boolean.TRUE.equals(u.get("active")));
        }
        var operators = s.list("SELECT id,active FROM platform_operators WHERE lower(email)=? LIMIT 1", account);
        if (!operators.isEmpty())
            return new Owner(
                    "OPERATOR",
                    null,
                    operators.getFirst().get("id").toString(),
                    Boolean.TRUE.equals(operators.getFirst().get("active")));
        return Owner.UNKNOWN;
    }

    /** Records {@code event} for the sign-in name {@code entered} (looked up to find its workspace). */
    public void record(String event, String entered, String detail, HttpServletRequest req) {
        String account = account(entered);
        if (account == null) return;
        try {
            insert(event, owner(account), account, detail, req);
        } catch (DataAccessException e) {
            log.warn("Could not record security event {} (request id {})", event, requestId(req), e);
        }
    }

    /** Records {@code event} for a signed-in workspace user. */
    public void record(String event, Actor a, String detail, HttpServletRequest req) {
        record(event, new Owner("USER", a.tenant(), a.id(), true), a.email(), detail, req);
    }

    /** Records {@code event} for a platform operator (no workspace can list it). */
    public void record(String event, Operator op, String detail, HttpServletRequest req) {
        record(event, new Owner("OPERATOR", null, op.id(), true), op.email(), detail, req);
    }

    void record(String event, Owner owner, String entered, String detail, HttpServletRequest req) {
        String account = account(entered);
        if (account == null) return;
        try {
            insert(event, owner, account, detail, req);
        } catch (DataAccessException e) {
            log.warn("Could not record security event {} (request id {})", event, requestId(req), e);
        }
    }

    private void insert(String event, Owner owner, String account, String detail, HttpServletRequest req) {
        String address = req == null ? null : RequestCorrelation.clientAddress(req);
        String ip = address != null && address.length() > 64 ? address.substring(0, 64) : address;
        String text = detail == null ? "" : detail.length() > 400 ? detail.substring(0, 400) : detail;
        String agent = req == null ? null : RequestCorrelation.userAgent(req);
        String request = requestId(req);
        // MB-1c: a workspace's event is written under its context; an operator's or an unknown name's (no workspace)
        // through V120's reviewed record_platform_security_event.
        if (owner.tenant() == null)
            s.db().query(
                            "SELECT record_platform_security_event(?,?,?,?,?,?,?,?,?)",
                            rs -> {},
                            Store.id(),
                            owner.id(),
                            owner.kind(),
                            account,
                            event,
                            text,
                            request,
                            ip,
                            agent);
        else
            TenantContext.run(
                    owner.tenant(),
                    () -> s.db().update(
                                    "INSERT INTO security_events(id,tenant_id,user_id,kind,account,event,detail,request_id,ip,user_agent) VALUES(?,?,?,?,?,?,?,?,?,?)",
                                    Store.id(),
                                    owner.tenant(),
                                    owner.id(),
                                    owner.kind(),
                                    account,
                                    event,
                                    text,
                                    request,
                                    ip,
                                    agent));
        if (!SIGN_IN_SUCCEEDED.equals(event))
            log.info(
                    "Security event {} for {} account from {} (request id {})",
                    event,
                    owner.kind(),
                    ip,
                    requestId(req));
    }

    private static String requestId(HttpServletRequest req) {
        String id = req == null ? null : RequestCorrelation.requestId(req);
        return id != null ? id : RequestCorrelation.currentRequestId();
    }
}
