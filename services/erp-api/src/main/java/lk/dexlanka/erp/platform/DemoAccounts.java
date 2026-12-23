package lk.dexlanka.erp.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The local demo's sample password sign-ins, listed on its sign-in page ({@code GET /api/auth/config}, {@code
 * demoAccounts}). The bean exists only with {@code app.demo=true} and without {@code app.hosted-demo} (the public
 * hosted demo has no operator and refuses password sign-ins), so no other profile seeds or sends these credentials.
 *
 * <p>It gives the demo platform operator ({@link OperatorBootstrap#DEMO_ID}, the database's one operator in a demo)
 * and the demo workspace's administrator ({@link DemoPersonas#ADMIN}) fixed, published, fictional passwords; any other
 * operator or user is never touched, and an account that does not exist is skipped. A sign-in of the demo operator
 * with its password is the platform persona ({@link SecurityConfig}): no two-step sign-in or step-up, like the persona
 * switch (ADR-008).
 */
@Component
@ConditionalOnExpression("${app.demo:false} and !${app.hosted-demo:false}")
@Order(DemoSeed.ORDER + 2)
class DemoAccounts implements ApplicationRunner {
    static final String OPERATOR_EMAIL = OperatorBootstrap.DEMO_EMAIL;
    static final String OPERATOR_PASSWORD = "DexDemo-SuperAdmin-2026";
    static final String ADMIN_PASSWORD = "DexDemo-Admin-2026";

    private final Store s;
    private final PasswordEncoder passwords;
    /** The accounts and sample password hashes set or confirmed at start, so the page's list needs no hashing. */
    private volatile List<String> operator;

    private volatile List<String> admin;

    DemoAccounts(Store s, PasswordEncoder passwords) {
        this.s = s;
        this.passwords = passwords;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        apply(OperatorBootstrap.DEMO_ID, DemoPersonas.TENANT, DemoPersonas.ADMIN.id());
    }

    /**
     * Sets the sample sign-ins of the operator {@code operatorId} and the user {@code adminId} when they exist. Runs at
     * start, before any session, so the session versions stay (the demo's persona sessions and seeds keep working).
     */
    void apply(String operatorId, String adminTenant, String adminId) {
        s.lockPlatform();
        this.operator = null;
        this.admin = null;
        var operator = s.list(
                "SELECT email,password_hash FROM platform_operators WHERE id=? AND retired_at IS NULL", operatorId);
        if (!operator.isEmpty()) {
            String hash = hash(operator.getFirst());
            if (!OPERATOR_EMAIL.equals(operator.getFirst().get("email"))
                    || !passwords.matches(OPERATOR_PASSWORD, hash)) {
                hash = passwords.encode(OPERATOR_PASSWORD);
                s.db().update("""
                        UPDATE platform_operators
                        SET email=?,password_hash=?,password_changed_at=now(),updated_at=now()
                        WHERE id=?""", OPERATOR_EMAIL, hash, operatorId);
            }
            this.operator = List.of(operatorId, hash);
        }
        var admin = s.list(
                "SELECT password_hash,must_change_password FROM users WHERE tenant_id=? AND id=?",
                adminTenant,
                adminId);
        if (!admin.isEmpty()) {
            String hash = hash(admin.getFirst());
            if (Boolean.TRUE.equals(admin.getFirst().get("must_change_password"))
                    || !passwords.matches(ADMIN_PASSWORD, hash)) {
                hash = passwords.encode(ADMIN_PASSWORD);
                s.db().update("""
                        UPDATE users
                        SET password_hash=?,must_change_password=false,password_changed_at=now(),updated_at=now()
                        WHERE tenant_id=? AND id=?""", hash, adminTenant, adminId);
            }
            this.admin = List.of(adminTenant, adminId, hash);
        }
    }

    private static String hash(Map<String, Object> row) {
        return String.valueOf(row.get("password_hash"));
    }

    /**
     * The sign-in page's list: the sample accounts that are active and still hold the password set at start (someone
     * may change it in the demo). Compares stored hashes only, so the unauthenticated config route does no hashing.
     */
    List<Map<String, String>> describe() {
        var accounts = new ArrayList<Map<String, String>>();
        var op = operator;
        if (op != null
                && !s.list(
                                "SELECT 1 FROM platform_operators WHERE id=? AND email=? AND password_hash=? AND active AND retired_at IS NULL",
                                op.get(0),
                                OPERATOR_EMAIL,
                                op.get(1))
                        .isEmpty())
            accounts.add(account("platform", "Super admin (platform operator)", OPERATOR_EMAIL, OPERATOR_PASSWORD));
        var user = admin;
        if (user != null) {
            var rows = s.list(
                    "SELECT email FROM users WHERE tenant_id=? AND id=? AND password_hash=? AND active",
                    user.get(0),
                    user.get(1),
                    user.get(2));
            if (!rows.isEmpty())
                accounts.add(account(
                        "admin",
                        "Workspace administrator",
                        String.valueOf(rows.getFirst().get("email")),
                        ADMIN_PASSWORD));
        }
        return accounts;
    }

    private static Map<String, String> account(String role, String label, String email, String password) {
        var m = new LinkedHashMap<String, String>();
        m.put("role", role);
        m.put("label", label);
        m.put("email", email);
        m.put("password", password);
        return m;
    }
}
