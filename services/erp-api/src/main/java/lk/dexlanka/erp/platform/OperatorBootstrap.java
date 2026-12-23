package lk.dexlanka.erp.platform;

import java.util.Locale;
import lk.dexlanka.erp.demo.DemoSeed;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the optional first operator after the tenant bootstrap. A login still requires two-step sign-in.
 *
 * <p>V114 (MB-0i): DexLanka has exactly one platform operator (unique index {@code platform_operators_exactly_one}).
 * This bootstrap creates it only on a database that has none, and refuses to create a second: a different {@code
 * PLATFORM_OPERATOR_EMAIL} on a database that already has its operator is ignored with a warning (the operator is
 * changed or recovered with {@link OperatorRecovery}, on the server). The demo creates its persona operator only when
 * there is no operator at all.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1)
class OperatorBootstrap implements ApplicationRunner {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OperatorBootstrap.class);
    static final String DEMO_ID = "demo-platform-operator";
    /** The demo operator's sign-in name (its sample password: {@link DemoAccounts}). */
    static final String DEMO_EMAIL = "superadmin@demo.dexlanka.test";

    private final Store s;
    private final PlatformAudit audit;
    private final PasswordEncoder passwords;
    private final boolean demo;
    private final String email;
    private final String password;

    OperatorBootstrap(
            Store s,
            PlatformAudit audit,
            PasswordEncoder passwords,
            @Value("${app.demo:false}") boolean demo,
            @Value("${app.platform-operator.email:}") String email,
            @Value("${app.platform-operator.password:}") String password) {
        this.s = s;
        this.audit = audit;
        this.passwords = passwords;
        this.demo = demo;
        this.email = email.strip().toLowerCase(Locale.ROOT);
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!demo && email.isBlank() && password.isEmpty()) return;
        s.lockPlatform();
        var existing = s.list("SELECT id,email FROM platform_operators WHERE retired_at IS NULL");
        if (demo) {
            if (existing.isEmpty())
                create(DEMO_ID, DEMO_EMAIL, "Sasha de Silva", Passwords.temporary(), "Demo platform operator");
            return;
        }
        if (!existing.isEmpty()) {
            if (!email.isBlank() && !email.equals(existing.getFirst().get("email")))
                log.warn(
                        "PLATFORM_OPERATOR_EMAIL is ignored: this database already has its one platform operator. Use scripts/operator-recovery.sh to change or recover it");
            return;
        }
        if (email.length() > 254
                || !email.matches("[^@\\s]+@[^@\\s]+")
                || password.length() < Passwords.MIN_LENGTH
                || password.length() > Passwords.MAX_LENGTH
                || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > Passwords.MAX_BYTES
                || password.strip().equalsIgnoreCase(email)) {
            throw new IllegalStateException(
                    "Set PLATFORM_OPERATOR_EMAIL and a PLATFORM_OPERATOR_PASSWORD of at least 16 characters and at most 72 UTF-8 bytes");
        }
        create(Store.id(), email, "Platform operator", password, "First operator from environment configuration");
    }

    private void create(String id, String address, String name, String credential, String detail) {
        try {
            s.db().update(
                            "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                            id,
                            address,
                            name,
                            passwords.encode(credential));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new IllegalStateException(
                    "DexLanka has exactly one platform operator; refusing to create another", e);
        }
        audit.log(null, "OPERATOR_BOOTSTRAPPED", null, address, detail, null, Store.values("email", address));
    }
}
