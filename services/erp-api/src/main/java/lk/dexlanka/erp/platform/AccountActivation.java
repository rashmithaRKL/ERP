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
import java.util.function.Supplier;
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
 *
 * <p>V114 (MB-0i): two more kinds of link use the same routes and rules. {@value #ADMIN_PURPOSE} links are issued by
 * the operator for an administrator it added or whose password it reset ({@link #issueAdmin}); they need the workspace
 * {@code ACTIVE} and the user an active {@code ADMIN} that must still set a password. The platform operator's own
 * break-glass link ({@code platform_operator_activation_tokens}, {@link #issueOperator}) is issued only by the
 * server-side {@link OperatorRecovery}; it sets the operator's password, after which the operator sets up two-step
 * sign-in again at the next sign-in.
 */
@Service
public class AccountActivation {
    public static final String PURPOSE = "FIRST_ADMIN_ACTIVATION";
    /** V114: a link for an administrator the operator added, or whose password it reset. */
    public static final String ADMIN_PURPOSE = "ADMIN_ACTIVATION";

    public static final Duration VALID_FOR = Duration.ofHours(24);
    /** V114: how long the operator's break-glass link lasts. */
    public static final Duration OPERATOR_VALID_FOR = Duration.ofMinutes(30);

    /** The {@code workspaceName} a check answers for the operator's own link. */
    static final String PLATFORM = PlatformBrand.PLATFORM;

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
                   p.email,u.name,u.role,u.active,p.must_change_password,u.person_id,
                   t.name AS workspace,t.status,t.first_admin_id,t.first_admin_password_claimed
            FROM account_activation_tokens a
            JOIN users u ON u.tenant_id=a.tenant_id AND u.id=a.user_id
            JOIN persons p ON p.id=u.person_id
            JOIN tenants t ON t.id=a.tenant_id
            WHERE a.token_hash=?""";

    private final Store s;
    private final PasswordEncoder passwords;
    private final PlatformAudit audit;
    private final SecurityEvents events;
    private final ActivationAttemptLimit limit;
    private final TransactionTemplate tx;
    private final WorkspaceLookup workspaces;
    private final Persons persons;

    AccountActivation(
            Store s,
            PasswordEncoder passwords,
            PlatformAudit audit,
            SecurityEvents events,
            ActivationAttemptLimit limit,
            PlatformTransactionManager transactions,
            WorkspaceLookup workspaces,
            Persons persons) {
        this.s = s;
        this.persons = persons;
        this.workspaces = workspaces;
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
        return issue(op, tenant, userId, PURPOSE);
    }

    /**
     * V114: issues an {@value #ADMIN_PURPOSE} link for {@code userId} (an administrator the operator added or whose
     * password it reset), revoking the user's earlier unused links. Runs inside the caller's transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Link issueAdmin(Operator op, String tenant, String userId) {
        return issue(op, tenant, userId, ADMIN_PURPOSE);
    }

    /** MB-1c: the operator writes into one workspace, under that workspace's context. */
    private Link issue(Operator op, String tenant, String userId, String purpose) {
        return TenantContext.call(tenant, () -> issueIn(op, tenant, userId, purpose));
    }

    private Link issueIn(Operator op, String tenant, String userId, String purpose) {
        String email = str(s.one("SELECT email FROM users WHERE tenant_id=? AND id=?", tenant, userId), "email");
        int revoked = revokeOpen(tenant, userId);
        String token = newToken();
        var row = s.db().queryForMap(
                        """
                        INSERT INTO account_activation_tokens(id,tenant_id,user_id,purpose,token_hash,created_by_operator,expires_at)
                        VALUES(?,?,?,?,?,?,now()+make_interval(hours => ?)) RETURNING expires_at""", Store.id(), tenant, userId, purpose, hash(token), op.id(), (int) VALID_FOR.toHours());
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

    /**
     * V114: the platform operator's break-glass link (server-side {@link OperatorRecovery} only), valid for {@link
     * #OPERATOR_VALID_FOR}; revokes the operator's earlier unused link. Runs inside the caller's transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Link issueOperator(String operatorId) {
        s.db().update(
                        "UPDATE platform_operator_activation_tokens SET revoked_at=now() WHERE operator_id=? AND used_at IS NULL AND revoked_at IS NULL",
                        operatorId);
        String token = newToken();
        var row = s.db().queryForMap("""
                        INSERT INTO platform_operator_activation_tokens(id,operator_id,token_hash,expires_at)
                        VALUES(?,?,?,now()+make_interval(mins => ?)) RETURNING expires_at""", Store.id(), operatorId, hash(token), (int) OPERATOR_VALID_FOR.toMinutes());
        return new Link(PATH + token, ((Timestamp) row.get("expires_at")).toInstant());
    }

    /** Revokes the user's unused links (also expired ones); returns how many. Joins the caller's transaction. */
    public int revokeOpen(String tenant, String userId) {
        return TenantContext.call(
                tenant,
                () -> s.db().update(
                                "UPDATE account_activation_tokens SET revoked_at=now() WHERE tenant_id=? AND user_id=? AND used_at IS NULL AND revoked_at IS NULL",
                                tenant,
                                userId));
    }

    /**
     * Revokes every link of the workspace that could still be used; returns how many. A suspended workspace's links
     * must not come back to life when it is reactivated. Joins the caller's transaction.
     */
    public int revokeOpenInWorkspace(String tenant) {
        return TenantContext.call(
                tenant,
                () -> s.db().update(
                                "UPDATE account_activation_tokens SET revoked_at=now() WHERE tenant_id=? AND used_at IS NULL AND revoked_at IS NULL AND expires_at>now()",
                                tenant));
    }

    /**
     * MB-1c: a link arrives before sign-in. Its workspace (V120 {@code workspace_of_activation_token}) is found first and
     * the rest runs under that workspace's context; without one (malformed, unknown or an operator's link) it runs
     * without a workspace context.
     */
    private <T> T inLinkWorkspace(String token, Supplier<T> work) {
        String workspace =
                token == null || !TOKEN.matcher(token).matches() ? null : workspaces.ofActivationToken(hash(token));
        return workspace == null ? work.get() : TenantContext.call(workspace, work);
    }

    /** {@code {email, workspaceName, expiresAt}} of a usable link; 400 {@code ACTIVATION_INVALID} otherwise. */
    public Map<String, Object> check(String token, HttpServletRequest req) {
        return inLinkWorkspace(token, () -> checkIn(token, req));
    }

    private Map<String, Object> checkIn(String token, HttpServletRequest req) {
        var found = find(token, false);
        if (found.row() == null) found = findOperator(token, false, found);
        if (!found.valid()) throw refuse(found, req);
        var r = found.row();
        var result = new LinkedHashMap<String, Object>();
        result.put("email", str(r, "email"));
        result.put("workspaceName", found.operator() ? PLATFORM : str(r, "workspace"));
        result.put("expiresAt", ((Timestamp) r.get("expires_at")).toInstant().toString());
        return result;
    }

    /**
     * Sets the first administrator's password with a usable link, in one transaction. A password that breaks the
     * {@link Passwords} rule is a 409 that leaves the link usable.
     */
    public void activate(String token, String password, HttpServletRequest req) {
        inLinkWorkspace(token, () -> {
            activateIn(token, password, req);
            return null;
        });
    }

    private void activateIn(String token, String password, HttpServletRequest req) {
        var refused = tx.execute(status -> {
            var found = find(token, true);
            if (found.row() == null) found = findOperator(token, true, found);
            if (!found.valid()) return found;
            if (found.operator()) {
                activateOperator(found.row(), password, req);
                return null;
            }
            var r = found.row();
            String tenant = str(r, "tenant_id");
            String user = str(r, "user_id");
            String email = str(r, "email");
            requireAcceptable(password, email);
            s.db().update("""
                            UPDATE users SET password_hash=?,must_change_password=false,password_changed_at=now(),
                                   session_version=session_version+1,updated_at=now()
                            WHERE tenant_id=? AND id=?""", passwords.encode(password), tenant, user);
            // V129: the write above reaches the person (users_mirror_credentials); its other memberships follow.
            persons.sync(str(r, "person_id"));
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
                    (PURPOSE.equals(r.get("purpose")) ? "The first administrator" : "The administrator")
                            + " set their own password with an activation link",
                    Store.values("status", "PENDING_ACTIVATION"),
                    Store.values("status", "ACTIVE"));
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

    /** V114: sets the operator's password with its break-glass link (inside {@link #activate}'s transaction). */
    private void activateOperator(Map<String, Object> r, String password, HttpServletRequest req) {
        String operator = str(r, "operator_id");
        String email = str(r, "email");
        requireAcceptable(password, email);
        s.db().update("""
                UPDATE platform_operators SET password_hash=?,password_changed_at=now(),session_version=session_version+1,
                       session_marker=NULL,updated_at=now()
                WHERE id=?""", passwords.encode(password), operator);
        s.db().update("UPDATE platform_operator_activation_tokens SET used_at=now() WHERE id=?", str(r, "id"));
        audit.log(
                new Operator(operator, email, str(r, "name")),
                "OPERATOR_ACTIVATED",
                null,
                email,
                "Set a new password with the break-glass link; two-step sign-in is set up at the next sign-in",
                Store.values("passwordSet", false),
                Store.values("passwordSet", true));
        events.record(
                SecurityEvents.ACTIVATION_SUCCEEDED,
                new SecurityEvents.Owner("OPERATOR", null, operator, true),
                email,
                "Operator password set with a break-glass link",
                req);
    }

    /**
     * A looked-up token: its row (null when nothing matched), why it cannot be used (null when it can) and whether it
     * is the operator's own link (V114).
     */
    private record Found(Map<String, Object> row, String problem, boolean operator) {
        Found(Map<String, Object> row, String problem) {
            this(row, problem, false);
        }

        boolean valid() {
            return problem == null;
        }
    }

    /**
     * V114: the operator's break-glass link, looked up when no workspace link matched ({@code notFound} is that
     * answer, returned again when this finds nothing either).
     */
    private Found findOperator(String token, boolean lock, Found notFound) {
        if (token == null || !TOKEN.matcher(token).matches()) return notFound;
        var rows = s.list("""
                SELECT a.id,a.operator_id,a.expires_at,a.used_at,a.revoked_at,(a.expires_at > now()) AS unexpired,
                       o.email,o.name,o.active,o.retired_at
                FROM platform_operator_activation_tokens a JOIN platform_operators o ON o.id=a.operator_id
                WHERE a.token_hash=?""" + (lock ? " FOR UPDATE OF a,o" : ""), hash(token));
        if (rows.isEmpty()) return notFound;
        var r = rows.getFirst();
        String problem;
        if (r.get("used_at") != null) problem = "Link already used";
        else if (r.get("revoked_at") != null) problem = "Link replaced by a newer one or revoked";
        else if (!Boolean.TRUE.equals(r.get("unexpired"))) problem = "Link expired";
        else if (!Boolean.TRUE.equals(r.get("active")) || r.get("retired_at") != null)
            problem = "Operator account no longer eligible";
        else problem = null;
        return new Found(r, problem, true);
    }

    /**
     * The token's row and its usability. With {@code lock}, inside a transaction: the workspace row first (the order
     * operator commands use), then the token and user rows.
     */
    private Found find(String token, boolean lock) {
        if (token == null || !TOKEN.matcher(token).matches()) return new Found(null, "Malformed activation link");
        // No workspace holds the token (inLinkWorkspace found none): not a workspace link, so no workspace table is
        // read.
        if (TenantContext.current() == null) return new Found(null, "Unknown activation link");
        String hash = hash(token);
        if (lock) {
            var owner = s.list("SELECT tenant_id FROM account_activation_tokens WHERE token_hash=?", hash);
            // Under row-level security this finds the token only in the context inLinkWorkspace set.
            if (owner.isEmpty()) return new Found(null, "Unknown activation link");
            s.list(
                    "SELECT id FROM tenants WHERE id=? FOR UPDATE",
                    owner.getFirst().get("tenant_id"));
        }
        var rows = s.list(FIND + (lock ? " FOR UPDATE OF a,u" : ""), hash);
        if (rows.isEmpty()) return new Found(null, "Unknown activation link");
        var r = rows.getFirst();
        String problem;
        boolean first = PURPOSE.equals(r.get("purpose"));
        if (!first && !ADMIN_PURPOSE.equals(r.get("purpose"))) problem = "Not an administrator activation link";
        else if (r.get("used_at") != null) problem = "Link already used";
        else if (r.get("revoked_at") != null) problem = "Link replaced by a newer one or revoked";
        else if (!Boolean.TRUE.equals(r.get("unexpired"))) problem = "Link expired";
        else if (!"ACTIVE".equals(r.get("status"))) problem = "Workspace suspended";
        else if ((first
                        && (!Objects.equals(r.get("user_id"), r.get("first_admin_id"))
                                || Boolean.TRUE.equals(r.get("first_admin_password_claimed"))))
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
        else if (found.operator())
            events.record(
                    SecurityEvents.ACTIVATION_FAILED,
                    new SecurityEvents.Owner(
                            "OPERATOR", null, str(r, "operator_id"), Boolean.TRUE.equals(r.get("active"))),
                    str(r, "email"),
                    found.problem(),
                    req);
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
