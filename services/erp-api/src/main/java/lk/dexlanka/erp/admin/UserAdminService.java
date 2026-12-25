package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Passwords;
import lk.dexlanka.erp.platform.Persons;
import lk.dexlanka.erp.platform.SignInSessions;
import lk.dexlanka.erp.platform.Store;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ADMIN user lifecycle: edit name and role, deactivate and reactivate, issue a temporary password. Account creation stays
 * {@code POST /api/users} ({@code catalog.CatalogService#user}).
 *
 * <p>Rules: a tenant always keeps at least one active ADMIN (also a database trigger); administrators cannot deactivate
 * themselves or reset their own password (they use the self-service change). Deactivation and resets increment {@code
 * users.session_version}, which ends the user's existing sessions on their next request ({@code platform.SessionGuard});
 * a role or name change takes effect on the user's next request without signing them out.
 *
 * <p>MB-28a: an administrator manages the accounts whose home company is the session company ({@code
 * users.default_company_id}; the role edited here is the role of that home membership). Another company's account
 * answers 404, so an administrator of one company cannot take over an account of another.
 *
 * <p>MB-2a/2c (V129): the password and two-step sign-in belong to the person, who may also be a member of other
 * workspaces. An administrator resets them only for a person whose one membership is in this workspace; anyone else
 * recovers through Forgot password, so no workspace administrator can take over a person's access to another
 * workspace. Deactivation, resets and {@link #revokeSessions} end the membership's registered sessions.
 */
@Service
public class UserAdminService {
    /** EP-1b: the audit record type of user changes ({@link Store#audit} with before/after values). */
    static final String USER = "USER";

    static final String OTHER_WORKSPACE =
            "This person also uses this sign-in in another workspace, so only they can change it: ask them to use Forgot password on the sign-in page";

    private final Store s;
    private final PasswordEncoder passwords;
    private final Persons persons;
    private final SignInSessions sessions;

    UserAdminService(Store s, PasswordEncoder passwords, Persons persons, SignInSessions sessions) {
        this.s = s;
        this.passwords = passwords;
        this.persons = persons;
        this.sessions = sessions;
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, AdminCommands.UserUpdate c, String key) {
        a.allow();
        return s.once(a, key, "user-update:" + id, c, () -> {
            var u = user(a, id);
            String name = c.name().strip();
            require(!name.isEmpty(), "Enter the user's name");
            var changes = new ArrayList<String>();
            if (!name.equals(u.get("name"))) changes.add("name " + u.get("name") + " → " + name);
            if (!c.role().equals(u.get("role"))) {
                require(
                        !"ADMIN".equals(c.role()) || !Boolean.TRUE.equals(u.get("warehouse_scoped")),
                        "Set this user's warehouse access to unrestricted before making them an administrator");
                if ("ADMIN".equals(u.get("role")) && Boolean.TRUE.equals(u.get("active")))
                    requireAnotherAdmin(a, id, "demote");
                changes.add("role " + label(u.get("role")) + " → " + label(c.role()));
            }
            s.db().update(
                            "UPDATE users SET name=?,role=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            name,
                            c.role(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "USER_UPDATED",
                    str(u, "email"),
                    changes.isEmpty() ? "Saved without changes" : String.join("; ", changes),
                    USER,
                    id,
                    Map.of("name", str(u, "name"), "role", str(u, "role")),
                    Map.of("name", name, "role", c.role()));
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> deactivate(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "user-deactivate:" + id, Map.of(), () -> {
            var u = user(a, id);
            require(!a.id().equals(id), "You cannot deactivate your own account");
            require(Boolean.TRUE.equals(u.get("active")), "This user is already inactive");
            if ("ADMIN".equals(u.get("role"))) requireAnotherAdmin(a, id, "deactivate");
            s.db().update(
                            "UPDATE users SET active=false,deactivated_at=now(),session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            id);
            sessions.revokeMembership(a.tenant(), id, "ACCOUNT");
            s.audit(
                    a,
                    "USER_DEACTIVATED",
                    str(u, "email"),
                    "Sign-in blocked; open sessions signed out",
                    USER,
                    id,
                    Map.of("active", true),
                    Map.of("active", false));
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> reactivate(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "user-reactivate:" + id, Map.of(), () -> {
            var u = user(a, id);
            require(!Boolean.TRUE.equals(u.get("active")), "This user is already active");
            s.db().update(
                            "UPDATE users SET active=true,deactivated_at=NULL,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "USER_REACTIVATED",
                    str(u, "email"),
                    "Sign-in allowed again as " + label(u.get("role")),
                    USER,
                    id,
                    Map.of("active", false),
                    Map.of("active", true));
            return result(a, id);
        });
    }

    /**
     * Issues a one-time temporary password, shown once in this response: the user must replace it at the next sign-in
     * and their open sessions end. The password is never stored in clear text, also not in the idempotency record, so
     * an idempotent replay answers {@code temporaryPassword: null} (issue a new reset to get another password).
     */
    @Transactional
    public Map<String, Object> resetPassword(Actor a, String id, String key) {
        a.allow();
        var issued = new String[1];
        var stored = s.once(a, key, "user-reset-password:" + id, Map.of(), () -> {
            var u = user(a, id);
            require(!a.id().equals(id), "Use Change password in your profile menu to change your own password");
            require(Boolean.TRUE.equals(u.get("active")), "Reactivate this user before resetting the password");
            String person = soleMembership(u);
            String temporary = Passwords.temporary();
            s.db().update(
                            "UPDATE persons SET password_hash=?,must_change_password=true,password_changed_at=now(),updated_at=now() WHERE id=?",
                            passwords.encode(temporary),
                            person);
            persons.sync(person);
            s.db().update(
                            "UPDATE users SET session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            id);
            sessions.revokeMembership(a.tenant(), id, "PASSWORD_RESET");
            s.audit(
                    a,
                    "USER_PASSWORD_RESET",
                    str(u, "email"),
                    "Temporary password issued; must be changed at the next sign-in; open sessions signed out",
                    USER,
                    id);
            issued[0] = temporary;
            return result(a, id);
        });
        var response = new LinkedHashMap<>(stored);
        response.put("temporaryPassword", issued[0]);
        return response;
    }

    /**
     * V17: turns off another user's two-step sign-in (a lost phone): the secret and recovery codes are removed and their
     * open sessions end. An administrator must set it up again at the next sign-in.
     */
    @Transactional
    public Map<String, Object> resetMfa(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "user-reset-mfa:" + id, Map.of(), () -> {
            var u = user(a, id);
            require(!a.id().equals(id), "Use Two-step sign-in in your profile menu to change your own");
            var p = s.one("SELECT id,mfa_enabled_at FROM persons WHERE id=? FOR UPDATE", u.get("person_id"));
            require(p.get("mfa_enabled_at") != null, "Two-step sign-in is not on for this user");
            String person = soleMembership(u);
            s.db().update(
                            "UPDATE persons SET mfa_secret=NULL,mfa_secret_bound_to=NULL,mfa_enabled_at=NULL,mfa_last_step=NULL,updated_at=now() WHERE id=?",
                            person);
            s.db().update("DELETE FROM person_recovery_codes WHERE person_id=?", person);
            persons.sync(person);
            s.db().update(
                            "UPDATE users SET session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            id);
            sessions.revokeMembership(a.tenant(), id, "ADMIN_REVOKED");
            s.audit(
                    a,
                    "USER_MFA_RESET",
                    str(u, "email"),
                    "Two-step sign-in turned off by an administrator; recovery codes removed; open sessions signed out",
                    USER,
                    id,
                    Map.of("mfa_enabled", true),
                    Map.of("mfa_enabled", false));
            return result(a, id);
        });
    }

    /**
     * MB-2c: signs a user out everywhere in this workspace: their registered sessions here end on their next request
     * (and so does any other session of the membership, through {@code session_version}). Their sessions in other
     * workspaces are not this administrator's to end.
     */
    @Transactional
    public Map<String, Object> revokeSessions(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "user-revoke-sessions:" + id, Map.of(), () -> {
            var u = user(a, id);
            require(!a.id().equals(id), "Use Signed-in devices in your profile menu to sign out your own sessions");
            int ended = sessions.revokeMembership(a.tenant(), id, "ADMIN_REVOKED");
            s.db().update(
                            "UPDATE users SET session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "USER_SESSIONS_REVOKED",
                    str(u, "email"),
                    "Signed out of this workspace on every device (" + ended + " registered session"
                            + (ended == 1 ? "" : "s") + ")",
                    USER,
                    id);
            return result(a, id);
        });
    }

    // ------------------------------------------------------------------ helpers

    /** The person of {@code u} when this membership is the person's only one; otherwise 409 {@link #OTHER_WORKSPACE}. */
    private String soleMembership(Map<String, Object> u) {
        String person = str(u, "person_id");
        require(persons.memberships(person).size() == 1, OTHER_WORKSPACE);
        return person;
    }

    /** MB-28a: an account of the session company (its home company); 404 for another company's account. */
    private Map<String, Object> user(Actor a, String id) {
        return s.one(
                "SELECT * FROM users WHERE tenant_id=? AND id=? AND default_company_id=? FOR UPDATE",
                a.tenant(),
                id,
                Store.company(a));
    }

    private void requireAnotherAdmin(Actor a, String id, String verb) {
        require(
                !s.list(
                                "SELECT 1 FROM users WHERE tenant_id=? AND id<>? AND role='ADMIN' AND active LIMIT 1",
                                a.tenant(),
                                id)
                        .isEmpty(),
                "You cannot " + verb + " the last active administrator; make another user an administrator first");
    }

    private Map<String, Object> result(Actor a, String id) {
        return new LinkedHashMap<>(s.one(UserQuery.COLUMNS + " WHERE u.tenant_id=? AND u.id=?", a.tenant(), id));
    }

    static String label(Object role) {
        String r = String.valueOf(role);
        return r.charAt(0) + r.substring(1).toLowerCase(java.util.Locale.ROOT);
    }
}
