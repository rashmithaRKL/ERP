package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.require;

import jakarta.servlet.http.HttpSession;
import java.util.Map;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The signed-in user's own password: verify the current one, store the new one, revoke the user's other sessions. Wrong
 * current passwords are attempt-limited per account ({@link PasswordAttemptLimit}, V9).
 *
 * <p>MB-2a/2c (V129): the password is the person's, so the change applies in every workspace of the person, and every
 * other session of the person, in any workspace, ends ({@link SignInSessions#revokeOthers}).
 */
@Service
class PasswordService {
    private final Store s;
    private final PasswordEncoder passwords;
    private final PasswordAttemptLimit attempts;
    private final SignInSessions sessions;
    private final Persons persons;

    PasswordService(
            Store s,
            PasswordEncoder passwords,
            PasswordAttemptLimit attempts,
            SignInSessions sessions,
            Persons persons) {
        this.s = s;
        this.passwords = passwords;
        this.attempts = attempts;
        this.sessions = sessions;
        this.persons = persons;
    }

    /** Idempotency payload: the actor plus salted password fingerprints, never the passwords themselves. */
    private record Fingerprint(String user, String current, String next) {}

    /**
     * Any role. Increments the membership's {@code session_version}, ends the person's other registered sessions and
     * clears {@code must_change_password}; the caller re-saves the current session ({@code keep}) with the new version.
     */
    @Transactional
    public Map<String, Object> change(Actor a, AccountCommands.ChangePassword c, String key, HttpSession keep) {
        attempts.check(a.id()); // 429 after too many wrong current passwords
        String salt = a.id() + ":" + key;
        var body = new Fingerprint(
                a.id(), Passwords.fingerprint(salt, c.currentPassword()), Passwords.fingerprint(salt, c.newPassword()));
        return s.once(a, key, "change-password", body, () -> {
            var u = s.one("SELECT * FROM users WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), a.id());
            require(Boolean.TRUE.equals(u.get("active")), "This account is inactive");
            var p = s.one("SELECT * FROM persons WHERE id=? FOR UPDATE", u.get("person_id"));
            if (!passwords.matches(c.currentPassword(), p.get("password_hash").toString())) {
                attempts.failed(a.id()); // kept in memory: the 409 rolls the transaction back
                require(false, "Your current password is incorrect");
            }
            Passwords.requireAcceptable(c.newPassword(), p.get("email").toString());
            require(
                    !passwords.matches(c.newPassword(), p.get("password_hash").toString()),
                    "Choose a password that is different from your current one");
            boolean forced = Boolean.TRUE.equals(p.get("must_change_password"));
            s.db().update(
                            "UPDATE persons SET password_hash=?,must_change_password=false,password_changed_at=now(),updated_at=now() WHERE id=?",
                            passwords.encode(c.newPassword()),
                            p.get("id"));
            persons.sync(p.get("id").toString());
            s.db().update(
                            "UPDATE users SET session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            a.id());
            int others = sessions.revokeOthers(p.get("id").toString(), keep, "PASSWORD_CHANGED");
            s.audit(
                    a,
                    "PASSWORD_CHANGED",
                    p.get("email").toString(),
                    (forced ? "Temporary password replaced by the account holder" : "Changed by the account holder")
                            + "; other sessions signed out" + (others > 0 ? " (" + others + ")" : ""));
            attempts.succeeded(a.id());
            return Map.of("status", "CHANGED");
        });
    }
}
