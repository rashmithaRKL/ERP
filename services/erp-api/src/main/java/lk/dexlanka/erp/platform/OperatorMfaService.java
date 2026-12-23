package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.require;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V42: a platform operator's own account: two-step sign-in (the V17 scheme of {@link MfaService} — {@link Totp}
 * codes, {@link MfaSecrets} encryption, one-time recovery codes and the same attempt limits — on {@code
 * platform_operators}) and the password change. Operators must use two-step sign-in: it cannot be turned off, and
 * {@link SessionGuard} serves an operator session only after the code step (or the set-up) succeeded. Every change is
 * recorded in the platform audit log.
 */
@Service
public class OperatorMfaService {
    /** Session attribute: this operator session passed the code step or the set-up (V42). */
    static final String VERIFIED = "dex.operator.verified";
    /** Session attribute: the session came from the demo persona switch (demo profile only; ADR-008 exemption). */
    static final String DEMO_PERSONA = "dex.demo.persona";

    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Store s;
    private final MfaSecrets secrets;
    private final PasswordEncoder passwords;
    private final PasswordAttemptLimit passwordAttempts;
    private final MfaAttemptLimit attempts;
    private final PlatformAudit audit;
    private LongSupplier clock = System::currentTimeMillis;

    OperatorMfaService(
            Store s,
            MfaSecrets secrets,
            PasswordEncoder passwords,
            PasswordAttemptLimit passwordAttempts,
            MfaAttemptLimit attempts,
            PlatformAudit audit) {
        this.s = s;
        this.secrets = secrets;
        this.passwords = passwords;
        this.passwordAttempts = passwordAttempts;
        this.attempts = attempts;
        this.audit = audit;
    }

    private record Fingerprint(String operator, String password, String code) {}

    private record PasswordFingerprint(String operator, String current, String next) {}

    /** The attempt-limit key: operators and workspace users never share a counter. */
    private static String limitKey(Operator op) {
        return "operator:" + op.id();
    }

    /** The two-step sign-in fields of {@code GET /api/auth/me} for an operator. */
    public Map<String, Object> status(Operator op) {
        var u = s.one("SELECT mfa_enabled_at FROM platform_operators WHERE id=?", op.id());
        var result = new LinkedHashMap<String, Object>();
        result.put("mfaEnabled", u.get("mfa_enabled_at") != null);
        result.put("mfaEnabledAt", u.get("mfa_enabled_at"));
        result.put("mfaRequired", true);
        result.put("recoveryCodesLeft", u.get("mfa_enabled_at") == null ? 0 : codesLeft(op));
        return result;
    }

    public boolean enabled(String operatorId) {
        return Boolean.TRUE.equals(s.db().queryForObject(
                        "SELECT mfa_enabled_at IS NOT NULL FROM platform_operators WHERE id=?",
                        Boolean.class,
                        operatorId));
    }

    /** A new secret for the authenticator app, kept in the session until {@link #enable} confirms it. */
    public Map<String, Object> setup(Operator op) {
        require(!enabled(op.id()), "Two-step sign-in is already on");
        String secret = Totp.newSecret();
        audit.log(op, "OPERATOR_MFA_SETUP_STARTED", null, op.email(), "Requested a two-step sign-in setup secret");
        var result = new LinkedHashMap<String, Object>();
        result.put("secret", secret);
        result.put("uri", Totp.uri(PlatformBrand.PRODUCT + " operators", op.email(), secret));
        result.put("issuer", PlatformBrand.PRODUCT + " operators");
        result.put("account", op.email());
        return result;
    }

    /** Confirms the set-up with the password and a code; issues recovery codes (shown once). */
    @Transactional
    public Map<String, Object> enable(Operator op, AccountCommands.MfaConfirm c, String key, String enrolling) {
        require(enrolling != null, "Start the set-up again: scan a new code with your authenticator app");
        var issued = new ArrayList<String>();
        var stored = s.once(op, key, "operator-mfa-enable", fingerprint(op, key, c), () -> {
            var u = lock(op);
            require(u.get("mfa_enabled_at") == null, "Two-step sign-in is already on");
            checkPassword(op, u, c.currentPassword());
            attempts.check(limitKey(op));
            var step = Totp.match(enrolling, c.code().strip(), clock.getAsLong() / 1000);
            if (step.isEmpty()) {
                attempts.failed(limitKey(op));
                require(false, "That code is not correct. Check that your phone's clock is set automatically");
            }
            attempts.succeeded(limitKey(op));
            s.db().update(
                            "UPDATE platform_operators SET mfa_secret=?,mfa_enabled_at=now(),mfa_last_step=?,session_version=session_version+1,updated_at=now() WHERE id=?",
                            secrets.encrypt(op.id(), enrolling),
                            step.getAsLong(),
                            op.id());
            issued.addAll(newRecoveryCodes(op));
            audit.log(
                    op,
                    "OPERATOR_MFA_ENABLED",
                    null,
                    op.email(),
                    "Two-step sign-in turned on; " + MfaService.RECOVERY_CODES + " recovery codes issued",
                    Map.of("mfaEnabled", false),
                    Map.of("mfaEnabled", true, "recoveryCodesLeft", MfaService.RECOVERY_CODES));
            return Map.of("status", "ENABLED");
        });
        return withCodes(stored, issued);
    }

    /** The code step of an operator's password sign-in (an authenticator code or an unused recovery code). */
    @Transactional
    public Map<String, Object> verify(Operator op, String code) {
        var u = lock(op);
        require(u.get("mfa_enabled_at") != null, "Two-step sign-in is not on for this account");
        String method = checkCode(op, u, code);
        audit.log(op, "OPERATOR_SIGNED_IN", null, op.email(), "Signed in with a password and " + label(method));
        var result = new LinkedHashMap<String, Object>();
        result.put("method", method);
        result.put("recoveryCodesLeft", codesLeft(op));
        return result;
    }

    /**
     * V114 (MB-0i): the step-up before a dangerous console action: the operator's password and an authenticator code (or
     * an unused recovery code, which is then used up), under the same attempt limits as the sign-in. Records
     * {@code OPERATOR_STEP_UP}; the caller marks the session ({@link OperatorStepUp}).
     */
    @Transactional
    public Map<String, Object> stepUp(Operator op, String password, String code) {
        var u = lock(op);
        require(u.get("mfa_enabled_at") != null, "Turn on two-step sign-in first");
        checkPassword(op, u, password);
        String method = checkCode(op, u, code);
        audit.log(
                op,
                "OPERATOR_STEP_UP",
                null,
                op.email(),
                "Confirmed the password and " + label(method) + " for the next " + OperatorStepUp.VALID_MINUTES
                        + " minutes");
        var result = new LinkedHashMap<String, Object>();
        result.put("method", method);
        result.put("recoveryCodesLeft", codesLeft(op));
        return result;
    }

    /** New recovery codes (the unused ones stop working); needs the password and a code. */
    @Transactional
    public Map<String, Object> regenerate(Operator op, AccountCommands.MfaConfirm c, String key) {
        var issued = new ArrayList<String>();
        var stored = s.once(op, key, "operator-mfa-recovery-codes", fingerprint(op, key, c), () -> {
            var u = lock(op);
            require(u.get("mfa_enabled_at") != null, "Turn on two-step sign-in first");
            checkPassword(op, u, c.currentPassword());
            checkCode(op, u, c.code());
            long before = codesLeft(op);
            s.db().update("DELETE FROM platform_operator_recovery_codes WHERE operator_id=?", op.id());
            issued.addAll(newRecoveryCodes(op));
            audit.log(
                    op,
                    "OPERATOR_RECOVERY_CODES_REGENERATED",
                    null,
                    op.email(),
                    MfaService.RECOVERY_CODES + " new recovery codes issued; the previous codes no longer work",
                    Map.of("recoveryCodesLeft", before),
                    Map.of("recoveryCodesLeft", MfaService.RECOVERY_CODES));
            return Map.of("status", "REGENERATED");
        });
        return withCodes(stored, issued);
    }

    /** Changes the operator's password (current password required); the operator's other sessions end. */
    @Transactional
    public Map<String, Object> changePassword(Operator op, AccountCommands.ChangePassword c, String key) {
        passwordAttempts.check(limitKey(op));
        String salt = op.id() + ":" + key;
        var body = new PasswordFingerprint(
                op.id(),
                Passwords.fingerprint(salt, c.currentPassword()),
                Passwords.fingerprint(salt, c.newPassword()));
        return s.once(op, key, "operator-change-password", body, () -> {
            var u = lock(op);
            checkPassword(op, u, c.currentPassword());
            Passwords.requireAcceptable(c.newPassword(), op.email());
            require(
                    !passwords.matches(c.newPassword(), u.get("password_hash").toString()),
                    "Choose a password that is different from your current one");
            s.db().update(
                            "UPDATE platform_operators SET password_hash=?,password_changed_at=now(),session_version=session_version+1,updated_at=now() WHERE id=?",
                            passwords.encode(c.newPassword()),
                            op.id());
            audit.log(
                    op,
                    "OPERATOR_PASSWORD_CHANGED",
                    null,
                    op.email(),
                    "Other sessions signed out",
                    Store.values("passwordChangedAt", u.get("password_changed_at")),
                    Store.values("passwordChangedAt", "now"));
            return Map.of("status", "CHANGED");
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> lock(Operator op) {
        var u = s.one("SELECT * FROM platform_operators WHERE id=? FOR UPDATE", op.id());
        require(Boolean.TRUE.equals(u.get("active")), "This operator account is inactive");
        return u;
    }

    private void checkPassword(Operator op, Map<String, Object> u, String password) {
        passwordAttempts.check(limitKey(op));
        if (!passwords.matches(password, u.get("password_hash").toString())) {
            passwordAttempts.failed(limitKey(op));
            require(false, "Your current password is incorrect");
        }
        passwordAttempts.succeeded(limitKey(op));
    }

    /**
     * An authenticator code or an unused recovery code. V114: a recovery code is checked even while the attempt limit
     * refuses authenticator codes (50 random bits each: guessing one is not feasible), so whoever learns the password
     * and sends wrong codes cannot keep the operator out.
     */
    private String checkCode(Operator op, Map<String, Object> u, String raw) {
        String code = raw == null ? "" : raw.strip().replace(" ", "");
        boolean totp = code.matches("\\d{" + Totp.DIGITS + "}");
        if (totp) attempts.check(limitKey(op));
        if (totp) {
            String secret = secrets.decrypt(op.id(), u.get("mfa_secret").toString());
            var step = Totp.match(secret, code, clock.getAsLong() / 1000);
            Object last = u.get("mfa_last_step");
            if (step.isPresent() && last != null && step.getAsLong() <= ((Number) last).longValue()) {
                attempts.failed(limitKey(op));
                require(false, "This code was already used. Wait for the next code in your authenticator app");
            }
            if (step.isPresent()) {
                s.db().update("UPDATE platform_operators SET mfa_last_step=? WHERE id=?", step.getAsLong(), op.id());
                attempts.succeeded(limitKey(op));
                return "TOTP";
            }
        } else {
            String normalized = code.replace("-", "").toLowerCase(Locale.ROOT);
            if (normalized.length() == 10
                    && s.db().update(
                                            "UPDATE platform_operator_recovery_codes SET used_at=now() WHERE operator_id=? AND code_hash=? AND used_at IS NULL",
                                            op.id(),
                                            MfaService.sha256(normalized))
                            == 1) {
                attempts.succeeded(limitKey(op));
                audit.log(
                        op,
                        "OPERATOR_RECOVERY_CODE_USED",
                        null,
                        op.email(),
                        "A recovery code was used; " + codesLeft(op) + " left");
                return "RECOVERY_CODE";
            }
        }
        attempts.failed(limitKey(op));
        require(false, "That code is not correct");
        return null;
    }

    private long codesLeft(Operator op) {
        return s.db().queryForObject(
                        "SELECT COUNT(*) FROM platform_operator_recovery_codes WHERE operator_id=? AND used_at IS NULL",
                        Long.class,
                        op.id());
    }

    private List<String> newRecoveryCodes(Operator op) {
        var codes = new ArrayList<String>();
        while (codes.size() < MfaService.RECOVERY_CODES) {
            var c = new StringBuilder();
            for (int i = 0; i < 10; i++) {
                if (i == 5) c.append('-');
                c.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
            String code = c.toString();
            if (codes.contains(code)) continue;
            codes.add(code);
            s.db().update(
                            "INSERT INTO platform_operator_recovery_codes(id,operator_id,code_hash) VALUES(?,?,?)",
                            Store.id(),
                            op.id(),
                            MfaService.sha256(code.replace("-", "")));
        }
        return codes;
    }

    private static String label(String method) {
        return "RECOVERY_CODE".equals(method) ? "a recovery code" : "an authenticator code";
    }

    private static Map<String, Object> withCodes(Map<String, Object> stored, List<String> issued) {
        var response = new LinkedHashMap<>(stored);
        response.put("recoveryCodes", issued.isEmpty() ? null : issued);
        return response;
    }

    private static Fingerprint fingerprint(Operator op, String key, AccountCommands.MfaConfirm c) {
        String salt = op.id() + ":" + key;
        return new Fingerprint(
                op.id(), Passwords.fingerprint(salt, c.currentPassword()), Passwords.fingerprint(salt, c.code()));
    }

    /** Tests only: a controllable clock in epoch millis ({@code null} restores the system clock). */
    public void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }
}
