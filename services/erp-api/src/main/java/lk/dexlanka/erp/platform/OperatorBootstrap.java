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

/** Creates the optional first operator after the tenant bootstrap. A login still requires two-step sign-in. */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1)
class OperatorBootstrap implements ApplicationRunner {
    static final String DEMO_ID = "demo-platform-operator";
    static final String DEMO_EMAIL = "demo.platform@dexlanka.test";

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
        if (demo) {
            if (s.list("SELECT id FROM platform_operators WHERE id=?", DEMO_ID).isEmpty())
                create(DEMO_ID, DEMO_EMAIL, "Sasha de Silva", Passwords.temporary(), "Demo platform operator");
            return;
        }
        if (!s.list("SELECT 1 FROM platform_operators LIMIT 1").isEmpty()) return;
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
        s.db().update(
                        "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                        id,
                        address,
                        name,
                        passwords.encode(credential));
        audit.log(null, "OPERATOR_BOOTSTRAPPED", null, address, detail);
    }
}
