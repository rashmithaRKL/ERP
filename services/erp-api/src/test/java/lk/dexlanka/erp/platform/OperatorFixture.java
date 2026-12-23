package lk.dexlanka.erp.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/**
 * V114 (MB-0i): DexLanka has exactly one platform operator (unique index {@code platform_operators_exactly_one}), and
 * every test class shares one database, so tests no longer create operators: they reset the one operator with {@link
 * #operator} and open a signed-in console session on it with {@link #session}.
 */
public final class OperatorFixture {
    public static final String ID = "test-platform-operator";
    public static final String EMAIL = "operator@platform.test";
    /** The session marker every fixture session holds (its SHA-256 is stored on the operator). */
    public static final String MARKER = "integration-test-operator-session-marker";

    private OperatorFixture() {}

    /**
     * The database's one operator, created on first use, reset to: {@code passwordHash}, active, two-step sign-in off,
     * no recovery codes, no open break-glass link, no sign-in delays, the fixture's session marker.
     */
    public static Operator operator(JdbcTemplate db, String passwordHash) {
        var rows = db.queryForList("SELECT id FROM platform_operators WHERE retired_at IS NULL");
        String id;
        if (rows.isEmpty()) {
            id = ID;
            db.update(
                    "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                    id,
                    EMAIL,
                    "Test platform operator",
                    passwordHash);
        } else id = rows.getFirst().get("id").toString();
        db.update("""
                UPDATE platform_operators
                SET password_hash=?,active=true,mfa_secret=NULL,mfa_enabled_at=NULL,mfa_last_step=NULL,session_marker=?,
                    updated_at=now()
                WHERE id=?""", passwordHash, Store.sha256(MARKER), id);
        db.update("DELETE FROM platform_operator_recovery_codes WHERE operator_id=?", id);
        db.update(
                "UPDATE platform_operator_activation_tokens SET revoked_at=now() WHERE operator_id=? AND used_at IS NULL AND revoked_at IS NULL",
                id);
        db.update("DELETE FROM platform_operator_sign_in_failures");
        var row = db.queryForMap("SELECT email,name FROM platform_operators WHERE id=?", id);
        String email = row.get("email").toString();
        db.update("DELETE FROM sign_in_lockouts WHERE account=?", SecurityEvents.account(email));
        db.update("DELETE FROM sign_in_attempts WHERE account=?", SecurityEvents.account(email));
        return new Operator(id, email, row.get("name").toString());
    }

    /**
     * A console session of {@code op} as if it had just finished two-step sign-in: verified, the current session
     * version and marker (this becomes the operator's one session), idle and absolute clocks started now, and a fresh
     * step-up.
     */
    public static MockHttpSession session(JdbcTemplate db, Operator op) {
        int version =
                db.queryForObject("SELECT session_version FROM platform_operators WHERE id=?", Integer.class, op.id());
        db.update("UPDATE platform_operators SET session_marker=? WHERE id=?", Store.sha256(MARKER), op.id());
        var principal = new OperatorUser(op, "unused", version);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(OperatorMfaService.VERIFIED, true);
        long now = System.currentTimeMillis();
        session.setAttribute(OperatorSessions.STARTED, now);
        session.setAttribute(OperatorSessions.LAST_SEEN, now);
        session.setAttribute(OperatorSessions.MARKER, MARKER);
        session.setAttribute(OperatorStepUp.CONFIRMED, now);
        return session;
    }

    /** The same session without its step-up. */
    public static MockHttpSession sessionWithoutStepUp(JdbcTemplate db, Operator op) {
        var session = session(db, op);
        session.removeAttribute(OperatorStepUp.CONFIRMED);
        return session;
    }
}
