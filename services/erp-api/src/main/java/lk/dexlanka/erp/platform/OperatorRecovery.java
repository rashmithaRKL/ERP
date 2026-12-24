package lk.dexlanka.erp.platform;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * V114 (MB-0i): break-glass recovery of DexLanka's one platform operator, for a lost password, a lost authenticator
 * with no recovery codes left, or a compromised account. There is no HTTP route to it: it runs only in a separate
 * process started on the server with {@code --app.operator.recovery.enabled=true} ({@link OperatorRecoveryRunner},
 * {@code scripts/operator-recovery.sh}, docs/deployment/OPERATIONS.md "Platform operator break-glass recovery").
 *
 * <p>It ends every operator session, makes the password unusable, turns two-step sign-in off and removes the recovery
 * codes, clears the operator's sign-in delays, and issues one activation link valid for {@link
 * AccountActivation#OPERATOR_VALID_FOR}. With an email address it changes the operator's address (a new person takes
 * over); on a database with no operator it creates the one operator. It never creates a second operator. Recorded in
 * the platform audit as {@code OPERATOR_RECOVERED} with before and after.
 */
@Component
public class OperatorRecovery {
    private final Store s;
    private final AccountActivation activations;
    private final PlatformAudit audit;
    private final WorkspaceLookup workspaces;

    OperatorRecovery(Store s, AccountActivation activations, PlatformAudit audit, WorkspaceLookup workspaces) {
        this.s = s;
        this.workspaces = workspaces;
        this.activations = activations;
        this.audit = audit;
    }

    /** The recovered operator and its single-use link. */
    public record Result(String operatorId, String email, AccountActivation.Link link) {}

    @Transactional
    public Result recover(String newEmail, String newName) {
        s.lockPlatform();
        String email =
                newEmail == null || newEmail.isBlank() ? null : newEmail.strip().toLowerCase(Locale.ROOT);
        String name = newName == null || newName.isBlank() ? null : newName.strip();
        if (email != null && !email.matches("[^@\\s]+@[^@\\s]+"))
            throw new IllegalArgumentException("app.operator.recovery.email is not an email address");
        if (name != null && name.length() > 160)
            throw new IllegalArgumentException("app.operator.recovery.name is longer than 160 characters");
        var rows = s.list("""
                SELECT o.id,o.email,o.name,o.active,o.mfa_enabled_at IS NOT NULL AS mfa,
                       (SELECT COUNT(*) FROM platform_operator_recovery_codes c WHERE c.operator_id=o.id AND c.used_at IS NULL)
                         AS codes
                FROM platform_operators o WHERE o.retired_at IS NULL FOR UPDATE""");
        if (email != null)
            if (workspaces.ofAccount(email) != null)
                throw new IllegalArgumentException(
                        "app.operator.recovery.email belongs to a workspace user; choose another address");
        String id;
        Map<String, Object> before;
        if (rows.isEmpty()) {
            if (email == null || name == null)
                throw new IllegalStateException(
                        "This database has no platform operator: give app.operator.recovery.email and app.operator.recovery.name");
            id = Store.id();
            s.db().update(
                            "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                            id,
                            email,
                            name,
                            activations.unusablePasswordHash());
            before = null;
        } else {
            var row = rows.getFirst();
            id = Store.str(row, "id");
            before = Store.values(
                    "email",
                    row.get("email"),
                    "name",
                    row.get("name"),
                    "active",
                    row.get("active"),
                    "mfaEnabled",
                    row.get("mfa"),
                    "recoveryCodesLeft",
                    ((Number) row.get("codes")).intValue());
            String oldEmail = Store.str(row, "email");
            s.db().update("""
                    UPDATE platform_operators
                    SET email=coalesce(?,email),name=coalesce(?,name),password_hash=?,active=true,
                        mfa_secret=NULL,mfa_enabled_at=NULL,mfa_last_step=NULL,session_version=session_version+1,
                        session_marker=NULL,updated_at=now()
                    WHERE id=?""", email, name, activations.unusablePasswordHash(), id);
            s.db().update("DELETE FROM platform_operator_recovery_codes WHERE operator_id=?", id);
            s.db().update("DELETE FROM sign_in_lockouts WHERE account=?", SecurityEvents.account(oldEmail));
            s.db().update("DELETE FROM sign_in_attempts WHERE account=?", SecurityEvents.account(oldEmail));
        }
        s.db().update("DELETE FROM platform_operator_sign_in_failures");
        var current = s.one("SELECT email,name FROM platform_operators WHERE id=?", id);
        String address = Store.str(current, "email");
        var link = activations.issueOperator(id);
        var after = new LinkedHashMap<String, Object>();
        after.put("email", address);
        after.put("name", current.get("name"));
        after.put("active", true);
        after.put("mfaEnabled", false);
        after.put("recoveryCodesLeft", 0);
        audit.log(
                null,
                "OPERATOR_RECOVERED",
                null,
                address,
                (before == null ? "Created the platform operator" : "Recovered the platform operator")
                        + " on the server: password and two-step sign-in reset, every session ended; one activation link valid until "
                        + link.expiresAt(),
                before,
                after);
        return new Result(id, address, link);
    }
}
