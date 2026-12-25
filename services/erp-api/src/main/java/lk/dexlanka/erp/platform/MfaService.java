package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.require;

import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Two-step sign-in (V17): authenticator set-up, the code step of a password sign-in, one-time recovery codes and turning
 * it off. Session state lives in {@link SessionGuard}'s session attributes ({@link #PENDING}, {@link #PASSWORD_SESSION},
 * {@link #ENROLLING}); the database holds the encrypted secret ({@link MfaSecrets}), the last accepted time step and the
 * hashed recovery codes. An administrator's reset is {@code admin.UserAdminService#resetMfa}.
 *
 * <p>MB-2a/2g (V129): the authenticator, its recovery codes and the attempt limits are the person's ({@code persons},
 * {@code person_recovery_codes}), so one set-up serves every workspace of the person. A secret set up from V129 on is
 * sealed with the person's id; one carried over by the backfill keeps the V17 user id it was sealed with ({@code
 * persons.mfa_secret_bound_to}). Turning it off is refused while {@link MfaPolicy} requires it in any membership.
 */
@Service
public class MfaService {
    /** Session attribute: epoch millis at which the password was accepted; the code is still due. */
    static final String PENDING = "dex.mfa.pending";
    /** Session attribute: this session began with a password sign-in, so the administrator set-up rule applies. */
    static final String PASSWORD_SESSION = "dex.mfa.password-session";
    /** Session attribute: the Base32 secret of a set-up in progress (not yet confirmed with a code). */
    static final String ENROLLING = "dex.mfa.enrolling";

    static final long PENDING_MILLIS = 5 * 60_000;
    static final int RECOVERY_CODES = 10;

    /** Lower case without 0/o, 1/l/i: recovery codes are written down and typed. */
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Store s;
    private final MfaSecrets secrets;
    private final MfaPolicy policy;
    private final PasswordEncoder passwords;
    private final PasswordAttemptLimit passwordAttempts;
    private final MfaAttemptLimit attempts;
    private final Persons persons;
    private final SignInSessions sessions;
    private LongSupplier clock = System::currentTimeMillis;

    MfaService(
            Store s,
            MfaSecrets secrets,
            MfaPolicy policy,
            PasswordEncoder passwords,
            PasswordAttemptLimit passwordAttempts,
            MfaAttemptLimit attempts,
            Persons persons,
            SignInSessions sessions) {
        this.s = s;
        this.secrets = secrets;
        this.policy = policy;
        this.passwords = passwords;
        this.passwordAttempts = passwordAttempts;
        this.attempts = attempts;
        this.persons = persons;
        this.sessions = sessions;
    }

    private record Fingerprint(String user, String password, String code) {}

    /** The signed-in user's two-step sign-in state for {@code /api/auth/me}. */
    public Map<String, Object> status(Actor a) {
        var u = s.one("""
                SELECT p.id AS person_id,p.mfa_enabled_at,t.demo FROM users u JOIN tenants t ON t.id=u.tenant_id
                JOIN persons p ON p.id=u.person_id WHERE u.tenant_id=? AND u.id=?""", a.tenant(), a.id());
        var result = new LinkedHashMap<String, Object>();
        result.put("mfaEnabled", u.get("mfa_enabled_at") != null);
        result.put("mfaEnabledAt", u.get("mfa_enabled_at"));
        result.put("mfaRequired", policy.required(a.role(), Boolean.TRUE.equals(u.get("demo"))));
        result.put(
                "recoveryCodesLeft",
                u.get("mfa_enabled_at") == null
                        ? 0
                        : codesLeft(u.get("person_id").toString()));
        return result;
    }

    /** Whether the person of {@code a} has two-step sign-in on (the password sign-in then asks for a code). */
    public boolean enabled(Actor a) {
        return Boolean.TRUE.equals(s.db().queryForObject(
                        "SELECT p.mfa_enabled_at IS NOT NULL FROM users u JOIN persons p ON p.id=u.person_id WHERE u.tenant_id=? AND u.id=?",
                        Boolean.class,
                        a.tenant(),
                        a.id()));
    }

    /**
     * Starts a set-up: a new secret for the authenticator app, kept in the session until {@link #enable} confirms it with
     * a code. Nothing is stored in the database yet.
     */
    public Map<String, Object> setup(Actor a) {
        require(!enabled(a), "Two-step sign-in is already on; turn it off first to move it to another phone");
        String secret = Totp.newSecret();
        var result = new LinkedHashMap<String, Object>();
        result.put("secret", secret);
        // MB-3b: the authenticator app lists the account under the workspace's name, not the vendor's.
        String issuer = PlatformBrand.issuer(
                s.db().queryForObject("SELECT name FROM tenants WHERE id=?", String.class, a.tenant()));
        result.put("uri", Totp.uri(issuer, a.email(), secret));
        result.put("issuer", issuer);
        result.put("account", a.email());
        return result;
    }

    /**
     * Confirms the set-up with the current password and a code from the app: stores the encrypted secret, issues
     * {@value #RECOVERY_CODES} recovery codes (shown once, never stored in clear text, so an idempotent replay answers
     * {@code recoveryCodes: null}) and signs the user's other sessions out.
     */
    @Transactional
    public Map<String, Object> enable(
            Actor a, AccountCommands.MfaConfirm c, String key, String enrolling, HttpSession keep) {
        require(enrolling != null, "Start the set-up again: scan a new code with your authenticator app");
        var issued = new ArrayList<String>();
        var stored = s.once(a, key, "mfa-enable", fingerprint(a, key, c), () -> {
            var p = lockPerson(a);
            String person = p.get("id").toString();
            require(p.get("mfa_enabled_at") == null, "Two-step sign-in is already on");
            checkPassword(person, p, c.currentPassword());
            attempts.check(person);
            var step = Totp.match(enrolling, c.code().strip(), clock.getAsLong() / 1000);
            if (step.isEmpty()) {
                attempts.failed(person);
                require(false, "That code is not correct. Check that your phone's clock is set automatically");
            }
            attempts.succeeded(person);
            s.db().update(
                            "UPDATE persons SET mfa_secret=?,mfa_secret_bound_to=?,mfa_enabled_at=now(),mfa_last_step=?,updated_at=now() WHERE id=?",
                            secrets.encrypt(person, enrolling),
                            person,
                            step.getAsLong(),
                            person);
            persons.sync(person);
            endOtherSessions(a, person, keep);
            issued.addAll(newRecoveryCodes(person));
            s.audit(
                    a,
                    "MFA_ENABLED",
                    a.email(),
                    "Two-step sign-in turned on with an authenticator app; " + RECOVERY_CODES
                            + " recovery codes issued; other sessions signed out");
            return Map.of("status", "ENABLED");
        });
        return withCodes(stored, issued);
    }

    /**
     * The second step of a password sign-in: an authenticator code (each 30-second code is accepted once) or an unused
     * recovery code, which is then spent.
     */
    @Transactional
    public Map<String, Object> verify(Actor a, String code) {
        var p = lockPerson(a);
        require(p.get("mfa_enabled_at") != null, "Two-step sign-in is not on for this account");
        String method = checkCode(a, p, code);
        var result = new LinkedHashMap<String, Object>();
        result.put("method", method);
        result.put("recoveryCodesLeft", codesLeft(p.get("id").toString()));
        return result;
    }

    /** New recovery codes (the unused ones stop working); needs the current password and a code. */
    @Transactional
    public Map<String, Object> regenerate(Actor a, AccountCommands.MfaConfirm c, String key) {
        var issued = new ArrayList<String>();
        var stored = s.once(a, key, "mfa-recovery-codes", fingerprint(a, key, c), () -> {
            var p = lockPerson(a);
            String person = p.get("id").toString();
            require(p.get("mfa_enabled_at") != null, "Turn on two-step sign-in first");
            checkPassword(person, p, c.currentPassword());
            checkCode(a, p, c.code());
            s.db().update("DELETE FROM person_recovery_codes WHERE person_id=?", person);
            issued.addAll(newRecoveryCodes(person));
            s.audit(
                    a,
                    "MFA_RECOVERY_CODES_REGENERATED",
                    a.email(),
                    RECOVERY_CODES + " new recovery codes issued; the previous codes no longer work");
            return Map.of("status", "REGENERATED");
        });
        return withCodes(stored, issued);
    }

    /**
     * Turns two-step sign-in off (not allowed while the policy requires it in any of the person's memberships); signs
     * the other sessions out.
     */
    @Transactional
    public Map<String, Object> disable(Actor a, AccountCommands.MfaConfirm c, String key, HttpSession keep) {
        return s.once(a, key, "mfa-disable", fingerprint(a, key, c), () -> {
            var p = lockPerson(a);
            String person = p.get("id").toString();
            require(p.get("mfa_enabled_at") != null, "Two-step sign-in is already off");
            require(
                    !policy.requiredForPerson(persons.roles(person)),
                    "Administrators must keep two-step sign-in on. Ask another administrator to reset it if you changed phones");
            checkPassword(person, p, c.currentPassword());
            checkCode(a, p, c.code());
            s.db().update(
                            "UPDATE persons SET mfa_secret=NULL,mfa_secret_bound_to=NULL,mfa_enabled_at=NULL,mfa_last_step=NULL,updated_at=now() WHERE id=?",
                            person);
            s.db().update("DELETE FROM person_recovery_codes WHERE person_id=?", person);
            persons.sync(person);
            endOtherSessions(a, person, keep);
            s.audit(a, "MFA_DISABLED", a.email(), "Turned off by the account holder; other sessions signed out");
            return Map.of("status", "DISABLED");
        });
    }

    // ------------------------------------------------------------------ helpers

    /** The person of {@code a}, locked, with the workspace's demo flag. */
    private Map<String, Object> lockPerson(Actor a) {
        var u = s.one(
                "SELECT u.person_id,t.demo FROM users u JOIN tenants t ON t.id=u.tenant_id WHERE u.tenant_id=? AND u.id=?",
                a.tenant(),
                a.id());
        var p = new LinkedHashMap<>(s.one("SELECT * FROM persons WHERE id=? FOR UPDATE", u.get("person_id")));
        p.put("demo", u.get("demo"));
        return p;
    }

    /** The membership's version moves on and the person's other registered sessions end (this one stays). */
    private void endOtherSessions(Actor a, String person, HttpSession keep) {
        s.db().update(
                        "UPDATE users SET session_version=session_version+1,updated_at=now() WHERE tenant_id=? AND id=?",
                        a.tenant(),
                        a.id());
        sessions.revokeOthers(person, keep, "REVOKED_OTHERS");
    }

    private void checkPassword(String person, Map<String, Object> p, String password) {
        passwordAttempts.check(person);
        if (!passwords.matches(password, p.get("password_hash").toString())) {
            passwordAttempts.failed(person);
            require(false, "Your current password is incorrect");
        }
        passwordAttempts.succeeded(person);
    }

    /** {@code TOTP} or {@code RECOVERY_CODE}; a 409 (and a counted failure) when the code is wrong or already used. */
    private String checkCode(Actor a, Map<String, Object> p, String raw) {
        String person = p.get("id").toString();
        attempts.check(person);
        String code = raw == null ? "" : raw.strip().replace(" ", "");
        if (code.matches("\\d{" + Totp.DIGITS + "}")) {
            String secret = secrets.decrypt(
                    p.get("mfa_secret_bound_to").toString(), p.get("mfa_secret").toString());
            var step = Totp.match(secret, code, clock.getAsLong() / 1000);
            Object last = p.get("mfa_last_step");
            if (step.isPresent() && last != null && step.getAsLong() <= ((Number) last).longValue()) {
                attempts.failed(person);
                require(false, "This code was already used. Wait for the next code in your authenticator app");
            }
            if (step.isPresent()) {
                s.db().update("UPDATE persons SET mfa_last_step=? WHERE id=?", step.getAsLong(), person);
                attempts.succeeded(person);
                return "TOTP";
            }
        } else {
            String normalized = code.replace("-", "").toLowerCase(Locale.ROOT);
            if (normalized.length() == 10
                    && s.db().update(
                                            "UPDATE person_recovery_codes SET used_at=now() WHERE person_id=? AND code_hash=? AND used_at IS NULL",
                                            person,
                                            sha256(normalized))
                            == 1) {
                attempts.succeeded(person);
                s.audit(
                        a,
                        "MFA_RECOVERY_CODE_USED",
                        a.email(),
                        "A recovery code was used; " + codesLeft(person) + " left");
                return "RECOVERY_CODE";
            }
        }
        attempts.failed(person);
        require(false, "That code is not correct");
        return null;
    }

    private long codesLeft(String person) {
        return s.db().queryForObject(
                        "SELECT COUNT(*) FROM person_recovery_codes WHERE person_id=? AND used_at IS NULL",
                        Long.class,
                        person);
    }

    private List<String> newRecoveryCodes(String person) {
        var codes = new ArrayList<String>();
        while (codes.size() < RECOVERY_CODES) {
            var c = new StringBuilder();
            for (int i = 0; i < 10; i++) {
                if (i == 5) c.append('-');
                c.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
            String code = c.toString();
            if (codes.contains(code)) continue;
            codes.add(code);
            s.db().update(
                            "INSERT INTO person_recovery_codes(id,person_id,code_hash) VALUES(?,?,?)",
                            Store.id(),
                            person,
                            sha256(code.replace("-", "")));
        }
        return codes;
    }

    private static Map<String, Object> withCodes(Map<String, Object> stored, List<String> issued) {
        var response = new LinkedHashMap<>(stored);
        response.put("recoveryCodes", issued.isEmpty() ? null : issued);
        return response;
    }

    private static Fingerprint fingerprint(Actor a, String key, AccountCommands.MfaConfirm c) {
        String salt = a.id() + ":" + key;
        return new Fingerprint(
                a.id(), Passwords.fingerprint(salt, c.currentPassword()), Passwords.fingerprint(salt, c.code()));
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tests only: a controllable clock in epoch millis ({@code null} restores the system clock). */
    public void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }
}
