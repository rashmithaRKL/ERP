package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.str;

import jakarta.servlet.http.HttpServletRequest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

/**
 * V97 (MB-0g): single-use activation links for a provisioned workspace's first administrator, in place of a temporary
 * password. No credential ever appears in an API response:
 *
 * <ul>
 *   <li><b>Issue</b> ({@link #issueFirstAdmin}, inside the operator command's transaction): revokes the user's earlier
 *       unused links and stores the SHA-256 of a new 256-bit {@link SecureRandom} token (base64url, 43 characters)
 *       valid for {@link #VALID_FOR}. The token is returned once as the link path {@code /activate#token=…}: in the URL
 *       fragment, so it never reaches a server access log. The caller keeps it out of its idempotency record.
 *   <li><b>Check</b> ({@link #check}) and <b>activate</b> ({@link #activate}), public and CSRF-protected: the token
 *       arrives in a JSON body and is looked up by its hash. Unknown, malformed, expired, used and revoked tokens, and
 *       tokens whose account is no longer eligible (workspace suspended, not the first administrator any more, password
 *       already claimed, deactivated, not ADMIN, no forced password change), all answer the same 400 {@code
 *       ACTIVATION_INVALID}, count towards {@link ActivationAttemptLimit} and are recorded as {@code ACTIVATION_FAILED}.
 *       The token is looked up first: a valid, eligible one is never refused for its address's earlier failures, while
 *       an unusable one from an address already over the limit gets 429 and nothing is recorded. Both routes also sit
 *       behind the in-memory {@link ActivationRateLimit}.
 *   <li>Activation sets the password under the {@link Passwords} rule (and bcrypt's 72-byte limit) with the shared
 *       encoder, clears {@code must_change_password} (the V42 trigger then marks {@code first_admin_password_claimed}),
 *       increments {@code session_version} and marks the token used, in one transaction. It does not sign anyone in:
 *       the administrator signs in normally next, where the two-step sign-in policy applies.
 * </ul>
 */
@Service
public class AccountActivation {
    public static final String PURPOSE = "FIRST_ADMIN_ACTIVATION";
    public static final Duration VALID_FOR = Duration.ofHours(24);

    /** The web route of a link; the token follows in the fragment. */
    static final String PATH = "/activate#token=";

    /** The {@code security_events.account} of a refused link that matches no account. */
    static final String LINK_ACCOUNT = "activation link";

    static final String INVALID = "ACTIVATION_INVALID";
    static final String INVALID_DETAIL =
            "This activation link is invalid, has expired or was already used. Ask your service provider for a new link.";

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String FIND = """
            SELECT a.id,a.tenant_id,a.user_id,a.purpose,a.expires_at,a.used_at,a.revoked_at,
                   (a.expires_at > now()) AS unexpired,
                   u.email,u.name,u.role,u.active,u.must_change_password,
                   t.name AS workspace,t.status,t.first_admin_id,t.first_admin_password_claimed
            FROM account_activation_tokens a
            JOIN users u ON u.tenant_id=a.tenant_id AND u.id=a.user_id
            JOIN tenants t ON t.id=a.tenant_id
            WHERE a.token_hash=?""";

    private final Store s;
    private final PasswordEncoder passwords;
    private final PlatformAudit audit;
    private final SecurityEvents events;
    private final ActivationAttemptLimit limit;
    private final TransactionTemplate tx;

    AccountActivation(
            Store s,
            PasswordEncoder passwords,
            PlatformAudit audit,
            SecurityEvents events,
            ActivationAttemptLimit limit,
            PlatformTransactionManager transactions) {
        this.s = s;
        this.passwords = passwords;
        this.audit = audit;
        this.events = events;
        this.limit = limit;
        this.tx = new TransactionTemplate(transactions);
    }

    /** An issued link: the path with the token in its fragment, and when it expires. */
    public record Link(String path, Instant expiresAt) {
        /** {@code {path, expiresAt}} for an API response (ISO-8601 instant). */
        public Map<String, Object> toMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("path", path);
            m.put("expiresAt", expiresAt.toString());
            return m;
        }

        @Override
        public String toString() {
            return "Link[expiresAt=" + expiresAt + "]";
        }
    }

    /** A new token: 32 random bytes, base64url without padding (43 characters). */
    static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** What the database stores and looks up: the lower-case hex SHA-256 of the token. */
    static String hash(String token) {
        return Store.sha256(token);
    }

    /**
     * A bcrypt hash of a random secret that is discarded at once: the password of an account that exists before its
     * holder has chosen one. It never matches anything a person can type, and checking it takes as long as any other.
     */
    public String unusablePasswordHash() {
        return passwords.encode(newToken());
    }

    /**
     * Issues the first-administrator activation link of {@code userId} in {@code tenant} for {@code op}, revoking the
     * user's earlier unused links. Runs inside the caller's transaction; records {@code ACTIVATION_ISSUED}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Link issueFirstAdmin(Operator op, String tenant, String userId) {
        String email = str(s.one("SELECT email FROM users WHERE tenant_id=? AND id=?", tenant, userId), "email");
        int revoked = revokeOpen(tenant, userId);
        String token = newToken();
        var row = s.db().queryForMap(
                        """
                        INSERT INTO account_activation_tokens(id,tenant_id,user_id,purpose,token_hash,created_by_operator,expires_at)
                        VALUES(?,?,?,?,?,?,now()+make_interval(hours => ?)) RETURNING expires_at""", Store.id(), tenant, userId, PURPOSE, hash(token), op.id(), (int) VALID_FOR.toHours());
        Instant expires = ((Timestamp) row.get("expires_at")).toInstant();
        events.record(
                SecurityEvents.ACTIVATION_ISSUED,
                new SecurityEvents.Owner("USER", tenant, userId, true),
                email,
                "Issued by " + op.name() + " (service provider); expires " + expires
                        + (revoked > 0 ? "; the earlier link no longer works" : ""),
                RequestCorrelation.current());
        return new Link(PATH + token, expires);
    }

    /** Revokes the user's unused links (also expired ones); returns how many. Joins the caller's transaction. */
    public int revokeOpen(String tenant, String userId) {
        return s.db().update(
                        "UPDATE account_activation_tokens SET revoked_at=now() WHERE tenant_id=? AND user_id=? AND used_at IS NULL AND revoked_at IS NULL",
                        tenant,
                        userId);
    }

    /**
     * Revokes every link of the workspace that could still be used; returns how many. A suspended workspace's links
     * must not come back to life when it is reactivated. Joins the caller's transaction.
     */
    public int revokeOpenInWorkspace(String tenant) {
        return s.db().update(
                        "UPDATE account_activation_tokens SET revoked_at=now() WHERE tenant_id=? AND used_at IS NULL AND revoked_at IS NULL AND expires_at>now()",
                        tenant);
    }

    /** {@code {email, workspaceName, expiresAt}} of a usable link; 400 {@code ACTIVATION_INVALID} otherwise. */
    public Map<String, Object> check(String token, HttpServletRequest req) {
        var found = find(token, false);
        if (!found.valid()) throw refuse(found, req);
        var r = found.row();
        var result = new LinkedHashMap<String, Object>();
        result.put("email", str(r, "email"));
        result.put("workspaceName", str(r, "workspace"));
        result.put("expiresAt", ((Timestamp) r.get("expires_at")).toInstant().toString());
        return result;
    }

    /**
     * Sets the first administrator's password with a usable link, in one transaction. A password that breaks the
     * {@link Passwords} rule is a 409 that leaves the link usable.
     */
    public void activate(String token, String password, HttpServletRequest req) {
        var refused = tx.execute(status -> {
            var found = find(token, true);
            if (!found.valid()) return found;
            var r = found.row();
            String tenant = str(r, "tenant_id");
            String user = str(r, "user_id");
            String email = str(r, "email");
            requireAcceptable(password, email);
            s.db().update("""
                            UPDATE users SET password_hash=?,must_change_password=false,password_changed_at=now(),
                                   session_version=session_version+1,updated_at=now()
                            WHERE tenant_id=? AND id=?""", passwords.encode(password), tenant, user);
            s.db().update(
                            "UPDATE account_activation_tokens SET used_at=now() WHERE tenant_id=? AND id=?",
                            tenant,
                            str(r, "id"));
            s.audit(
                    new Actor(user, tenant, email, str(r, "name"), str(r, "role")),
                    "PASSWORD_CHANGED",
                    email,
                    "Set by the account holder with an activation link from the service provider");
            audit.log(
                    null,
                    "WORKSPACE_ADMIN_ACTIVATED",
                    tenant,
                    email,
                    "The first administrator set their own password with an activation link");
            events.record(
                    SecurityEvents.ACTIVATION_SUCCEEDED,
                    new SecurityEvents.Owner("USER", tenant, user, true),
                    email,
                    "Password set with an activation link",
                    req);
            return null;
        });
        if (refused != null) throw refuse(refused, req);
    }

    /**
     * The {@link Passwords} rule (including bcrypt's 72-byte limit): 409 problem+json whose {@code detail} names the rule, with
     * the same text in {@code message} for clients that read that field.
     */
    private static void requireAcceptable(String password, String email) {
        try {
            Passwords.requireAcceptable(password, email);
        } catch (ResponseStatusException e) {
            var problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getReason());
            problem.setProperty("message", e.getReason());
            throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }
    }

    /** A looked-up token: its row (null when nothing matched) and why it cannot be used (null when it can). */
    private record Found(Map<String, Object> row, String problem) {
        boolean valid() {
            return problem == null;
        }
    }

    /**
     * The token's row and its usability. With {@code lock}, inside a transaction: the workspace row first (the order
     * operator commands use), then the token and user rows.
     */
    private Found find(String token, boolean lock) {
        if (token == null || !TOKEN.matcher(token).matches()) return new Found(null, "Malformed activation link");
        String hash = hash(token);
        if (lock) {
            var owner = s.list("SELECT tenant_id FROM account_activation_tokens WHERE token_hash=?", hash);
            if (owner.isEmpty()) return new Found(null, "Unknown activation link");
            s.list(
                    "SELECT id FROM tenants WHERE id=? FOR UPDATE",
                    owner.getFirst().get("tenant_id"));
        }
        var rows = s.list(FIND + (lock ? " FOR UPDATE OF a,u" : ""), hash);
        if (rows.isEmpty()) return new Found(null, "Unknown activation link");
        var r = rows.getFirst();
        String problem;
        if (!PURPOSE.equals(r.get("purpose"))) problem = "Not an administrator activation link";
        else if (r.get("used_at") != null) problem = "Link already used";
        else if (r.get("revoked_at") != null) problem = "Link replaced by a newer one or revoked";
        else if (!Boolean.TRUE.equals(r.get("unexpired"))) problem = "Link expired";
        else if (!"ACTIVE".equals(r.get("status"))) problem = "Workspace suspended";
        else if (!Objects.equals(r.get("user_id"), r.get("first_admin_id"))
                || Boolean.TRUE.equals(r.get("first_admin_password_claimed"))
                || !Boolean.TRUE.equals(r.get("active"))
                || !"ADMIN".equals(r.get("role"))
                || !Boolean.TRUE.equals(r.get("must_change_password")))
            problem = "Account no longer eligible for activation";
        else problem = null;
        return new Found(r, problem);
    }

    /**
     * The answer to a token that cannot be used, after the lookup. An address over {@link ActivationAttemptLimit} gets
     * 429 and nothing is written; otherwise the failure is counted, recorded as {@code ACTIVATION_FAILED} and the 400
     * {@code ACTIVATION_INVALID} answer is built.
     */
    private ErrorResponseException refuse(Found found, HttpServletRequest req) {
        var left = limit.blockedFor(req);
        if (!left.isZero()) return limit.refusal(left);
        var r = found.row();
        if (r == null)
            events.record(
                    SecurityEvents.ACTIVATION_FAILED, SecurityEvents.Owner.UNKNOWN, LINK_ACCOUNT, found.problem(), req);
        else
            events.record(
                    SecurityEvents.ACTIVATION_FAILED,
                    new SecurityEvents.Owner(
                            "USER", str(r, "tenant_id"), str(r, "user_id"), Boolean.TRUE.equals(r.get("active"))),
                    str(r, "email"),
                    found.problem(),
                    req);
        limit.failed(req);
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, INVALID_DETAIL);
        problem.setProperty("code", INVALID);
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
    }
}
