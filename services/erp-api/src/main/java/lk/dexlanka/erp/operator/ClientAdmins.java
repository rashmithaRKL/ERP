package lk.dexlanka.erp.operator;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.Persons;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.SecurityEvents;
import lk.dexlanka.erp.platform.SignInSessions;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceId;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V114 (MB-0i): the platform operator's management of a client workspace's administrators (users with role {@code
 * ADMIN}). Metadata only: never business data, never a password hash, MFA secret or recovery code. The operator never
 * sets or sees a password and cannot sign in as a client: a new administrator, or one whose password the operator
 * reset, sets their own password with a single-use {@link AccountActivation#ADMIN_PURPOSE} link.
 *
 * <p>Every write is idempotent ({@link Store#once(Operator, String, String, Object, java.util.function.Supplier)}, with
 * the platform lock, then the workspace row), needs a current step-up ({@code platform.OperatorStepUp}, applied to the
 * whole console) and is recorded in the platform audit and in the workspace's own audit trail with before and after
 * values. An unknown workspace, an unknown user, another workspace's user and a non-ADMIN user all answer the same 404.
 */
@Service
class ClientAdmins {
    static final String NOT_FOUND = "Not found";

    private final Store s;
    private final AccountActivation activations;
    private final PlatformAudit audit;
    private final Entitlements entitlements;
    private final WorkspaceLookup workspaces;
    private final Persons persons;
    private final SignInSessions sessions;

    ClientAdmins(
            Store s,
            AccountActivation activations,
            PlatformAudit audit,
            Entitlements entitlements,
            WorkspaceLookup workspaces,
            Persons persons,
            SignInSessions sessions) {
        this.s = s;
        this.persons = persons;
        this.sessions = sessions;
        this.workspaces = workspaces;
        this.activations = activations;
        this.audit = audit;
        this.entitlements = entitlements;
    }

    private static final String ADMINS = """
            SELECT u.id,u.name,u.email,u.active,u.must_change_password,u.mfa_enabled_at IS NOT NULL AS mfa,
                   u.last_login_at,u.created_at,(u.id=t.first_admin_id) AS first_admin,l.locked_until,
                   (SELECT max(a.expires_at) FROM account_activation_tokens a
                     WHERE a.tenant_id=u.tenant_id AND a.user_id=u.id AND a.used_at IS NULL AND a.revoked_at IS NULL
                       AND a.expires_at>now()) AS activation_expires
            FROM users u JOIN tenants t ON t.id=u.tenant_id
            LEFT JOIN sign_in_lockouts l ON l.account=lower(u.email) AND l.locked_until>now()
            WHERE u.tenant_id=? AND u.role='ADMIN'
            """;

    @Transactional
    public Map<String, Object> list(Operator op, @WorkspaceId String tenant) {
        var workspace = workspace(tenant, false);
        var rows = s.list(ADMINS + "ORDER BY u.created_at,u.id", tenant).stream()
                .map(ClientAdmins::row)
                .toList();
        var entitlement = entitlements.of(tenant);
        var result = new LinkedHashMap<String, Object>();
        result.put("workspaceId", tenant);
        result.put("workspaceName", str(workspace, "name"));
        result.put("workspaceStatus", str(workspace, "status"));
        result.put("seatLimit", entitlement.seatLimit());
        result.put("seatsUsed", entitlements.seatsUsed(tenant));
        result.put("rows", rows);
        audit.log(
                op,
                "WORKSPACE_ADMINS_VIEWED",
                tenant,
                str(workspace, "name"),
                "Viewed the workspace's administrators (" + rows.size() + ")");
        return result;
    }

    @Transactional
    public Map<String, Object> add(
            Operator op, @WorkspaceId String tenant, ClientAdminCommands.AddAdmin c, String key) {
        var issued = new AccountActivation.Link[1];
        var stored = s.once(op, key, "workspace-admin-add:" + tenant, c, () -> {
            var workspace = workspace(tenant, true);
            require("ACTIVE".equals(workspace.get("status")), "Reactivate this workspace first");
            String name = c.name().strip();
            String email = c.email().strip().toLowerCase(Locale.ROOT);
            require(!name.isEmpty(), "Enter the administrator's name");
            require(
                    workspaces.ofAccount(email) == null,
                    "A workspace user with this email address already exists; choose another address");
            require(
                    s.list("SELECT 1 FROM platform_operators WHERE lower(email)=?", email)
                            .isEmpty(),
                    "This email address belongs to the platform operator; choose another address");
            String id = Store.id();
            // Active but without a usable password: nobody can sign in until the link is used. The V42 seat trigger
            // refuses the insert (409) when the plan's active users are all in use.
            s.db().update(
                            "INSERT INTO users(id,tenant_id,email,name,password_hash,role,must_change_password) VALUES(?,?,?,?,?,'ADMIN',true)",
                            id,
                            tenant,
                            email,
                            name,
                            activations.unusablePasswordHash());
            issued[0] = activations.issueAdmin(op, tenant, id);
            var after = Store.values("name", name, "email", email, "role", "ADMIN", "status", "PENDING_ACTIVATION");
            record(
                    op,
                    workspace,
                    id,
                    email,
                    "WORKSPACE_ADMIN_ADDED",
                    reasonWithLink(c.reason(), issued[0]),
                    null,
                    after);
            var result = new LinkedHashMap<String, Object>();
            result.put("id", id);
            result.put("workspaceId", tenant);
            result.put("name", name);
            result.put("email", email);
            result.put("status", "PENDING_ACTIVATION");
            return result;
        });
        return withActivation(stored, issued[0]);
    }

    @Transactional
    public Map<String, Object> disable(
            Operator op, @WorkspaceId String tenant, String user, ClientAdminCommands.Reason c, String key) {
        return change(op, tenant, user, c, key, "disable", (u) -> {
            require(Boolean.TRUE.equals(u.get("active")), "This login is already disabled");
            s.db().update(
                            "UPDATE users SET active=false,session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                            tenant,
                            user);
            int links = activations.revokeOpen(tenant, user);
            return new Change(
                    "WORKSPACE_ADMIN_DISABLED",
                    c.reason().strip() + " (signed out everywhere" + (links > 0 ? "; open activation link revoked" : "")
                            + ")",
                    "DISABLED",
                    Map.of("status", "DISABLED"));
        });
    }

    @Transactional
    public Map<String, Object> enable(
            Operator op, @WorkspaceId String tenant, String user, ClientAdminCommands.Reason c, String key) {
        return change(op, tenant, user, c, key, "enable", (u) -> {
            require(!Boolean.TRUE.equals(u.get("active")), "This login is already enabled");
            s.db().update("UPDATE users SET active=true,updated_at=now() WHERE tenant_id=? AND id=?", tenant, user);
            String status = Boolean.TRUE.equals(u.get("must_change_password")) ? "PENDING_ACTIVATION" : "ACTIVE";
            return new Change("WORKSPACE_ADMIN_ENABLED", c.reason().strip(), status, Map.of("status", status));
        });
    }

    @Transactional
    public Map<String, Object> resetPassword(
            Operator op, @WorkspaceId String tenant, String user, ClientAdminCommands.Reason c, String key) {
        var issued = new AccountActivation.Link[1];
        var stored = change(op, tenant, user, c, key, "reset-password", (u) -> {
            require("ACTIVE".equals(u.get("workspace_status")), "Reactivate this workspace first");
            require(Boolean.TRUE.equals(u.get("active")), "Enable this login first");
            s.db().update("""
                    UPDATE users SET password_hash=?,must_change_password=true,session_version=session_version+1,
                           updated_at=now()
                    WHERE tenant_id=? AND id=?""", activations.unusablePasswordHash(), tenant, user);
            // V129: the password is the person's; every membership and every session of the person follows.
            signedOutEverywhere(tenant, user, "PASSWORD_RESET");
            issued[0] = activations.issueAdmin(op, tenant, user);
            return new Change(
                    "WORKSPACE_ADMIN_PASSWORD_RESET",
                    reasonWithLink(c.reason(), issued[0]) + "; the old password no longer works and sessions ended",
                    "PENDING_ACTIVATION",
                    Map.of("status", "PENDING_ACTIVATION"));
        });
        return withActivation(stored, issued[0]);
    }

    @Transactional
    public Map<String, Object> resetMfa(
            Operator op, @WorkspaceId String tenant, String user, ClientAdminCommands.Reason c, String key) {
        return change(op, tenant, user, c, key, "reset-mfa", (u) -> {
            require(Boolean.TRUE.equals(u.get("mfa")), "Two-step sign-in is not on for this administrator");
            s.db().update(
                            "UPDATE users SET mfa_secret=NULL,mfa_enabled_at=NULL,mfa_last_step=NULL,session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                            tenant,
                            user);
            s.db().update("DELETE FROM mfa_recovery_codes WHERE tenant_id=? AND user_id=?", tenant, user);
            signedOutEverywhere(tenant, user, "ADMIN_REVOKED");
            var result = new LinkedHashMap<String, Object>();
            result.put("mfaEnabled", false);
            return new Change(
                    "WORKSPACE_ADMIN_MFA_RESET",
                    c.reason().strip() + " (recovery codes removed; sessions ended; set up again at the next sign-in)",
                    null,
                    result,
                    Map.of("mfaEnabled", true),
                    Map.of("mfaEnabled", false));
        });
    }

    @Transactional
    public Map<String, Object> unlock(
            Operator op, @WorkspaceId String tenant, String user, ClientAdminCommands.Reason c, String key) {
        return change(op, tenant, user, c, key, "unlock", (u) -> {
            String account = SecurityEvents.account(str(u, "email"));
            boolean wasLocked = u.get("locked_until") != null;
            s.db().update("DELETE FROM sign_in_lockouts WHERE account=?", account);
            s.db().update("DELETE FROM sign_in_attempts WHERE account=?", account);
            var result = new LinkedHashMap<String, Object>();
            result.put("locked", false);
            result.put("wasLocked", wasLocked);
            return new Change(
                    "WORKSPACE_ADMIN_UNLOCKED",
                    c.reason().strip() + (wasLocked ? "" : " (was not locked; failed sign-ins cleared)"),
                    null,
                    result,
                    Map.of("locked", wasLocked),
                    Map.of("locked", false));
        });
    }

    @Transactional
    public Map<String, Object> activationLink(
            Operator op, @WorkspaceId String tenant, String user, ClientAdminCommands.Reason c, String key) {
        var issued = new AccountActivation.Link[1];
        var stored = change(op, tenant, user, c, key, "activation-link", (u) -> {
            require("ACTIVE".equals(u.get("workspace_status")), "Reactivate this workspace first");
            require(
                    Boolean.TRUE.equals(u.get("active")) && Boolean.TRUE.equals(u.get("must_change_password")),
                    "This administrator has already set their own password; use a password reset instead");
            issued[0] = activations.issueAdmin(op, tenant, user);
            return new Change(
                    "WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED",
                    reasonWithLink(c.reason(), issued[0]) + "; the earlier link no longer works",
                    null,
                    new LinkedHashMap<>(),
                    null,
                    null);
        });
        return withActivation(stored, issued[0]);
    }

    // ------------------------------------------------------------------ helpers

    /** What one command did: audit code and detail, the new status (or null) and the extra response fields. */
    private record Change(
            String action,
            String detail,
            String status,
            Map<String, Object> response,
            Map<String, Object> before,
            Map<String, Object> after) {
        Change(String action, String detail, String status, Map<String, Object> after) {
            this(action, detail, status, Map.of(), null, after);
        }
    }

    /**
     * One idempotent command on one administrator: the platform lock (in {@code once}), the workspace row, then the
     * user row; the work, then both audit entries. The response is {@code {id, status?}} plus the change's fields.
     */
    private Map<String, Object> change(
            Operator op,
            String tenant,
            String user,
            ClientAdminCommands.Reason c,
            String key,
            String verb,
            Function<Map<String, Object>, Change> work) {
        return s.once(op, key, "workspace-admin-" + verb + ":" + tenant + ":" + user, c, () -> {
            var workspace = workspace(tenant, true);
            var u = admin(tenant, user);
            var change = work.apply(u);
            Map<String, Object> before = change.before();
            Map<String, Object> after = change.after();
            if (before == null && after != null && after.containsKey("status")) before = Map.of("status", status(u));
            record(op, workspace, user, str(u, "email"), change.action(), change.detail(), before, after);
            var result = new LinkedHashMap<String, Object>();
            result.put("id", user);
            if (change.status() != null) result.put("status", change.status());
            result.putAll(change.response());
            return result;
        });
    }

    /** The workspace row (locked for a write); 404 {@value #NOT_FOUND} when there is none. */
    private Map<String, Object> workspace(String tenant, boolean lock) {
        var rows = s.list(
                "SELECT id,name,status,first_admin_id FROM tenants WHERE id=?" + (lock ? " FOR UPDATE" : ""), tenant);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, NOT_FOUND);
        return rows.getFirst();
    }

    /** An ADMIN of {@code tenant}, locked; the same 404 for any other user id. */
    private Map<String, Object> admin(String tenant, String user) {
        var rows = s.list("""
                SELECT u.id,u.email,u.name,u.active,u.must_change_password,u.mfa_enabled_at IS NOT NULL AS mfa,
                       t.status AS workspace_status,
                       (SELECT locked_until FROM sign_in_lockouts l WHERE l.account=lower(u.email) AND l.locked_until>now())
                         AS locked_until
                FROM users u JOIN tenants t ON t.id=u.tenant_id
                WHERE u.tenant_id=? AND u.id=? AND u.role='ADMIN' FOR UPDATE OF u""", tenant, user);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, NOT_FOUND);
        return rows.getFirst();
    }

    private static String status(Map<String, Object> u) {
        if (!Boolean.TRUE.equals(u.get("active"))) return "DISABLED";
        return Boolean.TRUE.equals(u.get("must_change_password")) ? "PENDING_ACTIVATION" : "ACTIVE";
    }

    private static Map<String, Object> row(Map<String, Object> u) {
        var r = new LinkedHashMap<String, Object>();
        r.put("id", u.get("id"));
        r.put("name", u.get("name"));
        r.put("email", u.get("email"));
        r.put("status", status(u));
        r.put("firstAdmin", Boolean.TRUE.equals(u.get("first_admin")));
        r.put("mfaEnabled", Boolean.TRUE.equals(u.get("mfa")));
        r.put("locked", u.get("locked_until") != null);
        r.put("lockedUntil", u.get("locked_until"));
        r.put("lastSignInAt", u.get("last_login_at"));
        r.put("createdAt", u.get("created_at"));
        r.put("activationExpiresAt", u.get("activation_expires"));
        return r;
    }

    /** Platform audit and the workspace's audit trail (shown there as done by the service provider). */
    private void record(
            Operator op,
            Map<String, Object> workspace,
            String user,
            String email,
            String action,
            String detail,
            Map<String, Object> before,
            Map<String, Object> after) {
        String tenant = str(workspace, "id");
        audit.log(op, action, tenant, email, detail, before, after);
        s.audit(ProvisioningService.tenantActor(op, tenant), action, email, detail, "USER", user, before, after);
    }

    private static String reasonWithLink(String reason, AccountActivation.Link link) {
        return reason.strip() + " (activation link valid until " + link.expiresAt() + ")";
    }

    /** The stored command result plus {@code activation}: the link issued by this call, or null on a replay. */
    private static Map<String, Object> withActivation(Map<String, Object> stored, AccountActivation.Link issued) {
        var response = new LinkedHashMap<>(stored);
        response.put("activation", issued == null ? null : issued.toMap());
        return response;
    }

    /** The person of the membership: credentials copied to every membership, every registered session ended. */
    private void signedOutEverywhere(String tenant, String user, String reason) {
        String person = str(s.one("SELECT person_id FROM users WHERE tenant_id=? AND id=?", tenant, user), "person_id");
        persons.sync(person);
        sessions.revokeOthers(person, null, reason);
    }
}
