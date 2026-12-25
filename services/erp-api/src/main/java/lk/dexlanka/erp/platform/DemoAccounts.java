package lk.dexlanka.erp.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
 *
 * <p>It also gives the three sample users of the fictional {@value #CLIENT} client workspace (seeded by {@code
 * pos.CakeRBakersDemoSeed}) their published passwords in the same way: only active users of that demo workspace with
 * exactly the listed emails, no forced password change, session versions kept. It is a demo workspace, so two-step
 * sign-in stays optional for its owner, as for the demo administrator.
 *
 * <p>The repository is public, so every committed sample password (and the client owner's supervisor PIN) can be
 * replaced at start with {@code app.demo.passwords.operator}, {@code .admin}, {@code .cakerbakers-owner}, {@code
 * .cakerbakers-cashier}, {@code .cakerbakers-accounts} (at least 12 characters) and {@code .cakerbakers-pin} (6 digits);
 * env {@code APP_DEMO_PASSWORDS_OPERATOR} and so on. A set value is applied at every start, also on an existing demo
 * database, exactly like the defaults; an unset one keeps the committed default. The values are never logged.
 *
 * <p>Only the sample sign-ins named in {@code app.demo.sample-accounts} ({@code APP_DEMO_SAMPLE_ACCOUNTS}; default
 * {@value #DEFAULT_ENABLED}, of {@link #KEYS}) work. At every start, also on an existing database, every other one that
 * still opens with its committed (or overridden) password gets a random, unknown password hash and a session version
 * bump, so that password stops working and its sessions end; the users stay (seeds and history reference them, and they still act as staff in the seeded data). The operator
 * is enabled only together with a private {@code app.demo.passwords.operator}: its committed password never works.
 */
@Component
@ConditionalOnExpression("${app.demo:false} and !${app.hosted-demo:false}")
@Order(DemoSeed.ORDER + 2)
public class DemoAccounts implements ApplicationRunner {
    static final String OPERATOR_EMAIL = OperatorBootstrap.DEMO_EMAIL;
    /** The committed super-admin password: published, so never accepted (the operator needs a private one). */
    static final String OPERATOR_PASSWORD = "DexDemo-SuperAdmin-2026";

    static final String ADMIN_PASSWORD = "DexDemo-Admin-2026";

    /** The sample client workspace ({@code tenants.name}), also the panel's client label. */
    public static final String CLIENT = "Choice Of Collection";

    public static final String CLIENT_OWNER_EMAIL = "owner@choiceofcollection.demo";
    public static final String CLIENT_CASHIER_EMAIL = "cashier@choiceofcollection.demo";
    public static final String CLIENT_ACCOUNTS_EMAIL = "accounts@choiceofcollection.demo";

    /** A sample sign-in of the client workspace: panel role key, label, email and published password. */
    record ClientAccount(String role, String label, String email, String password) {}

    static final List<ClientAccount> CLIENT_ACCOUNTS = List.of(
            new ClientAccount("cakerbakers-owner", "Owner (administrator)", CLIENT_OWNER_EMAIL, "CakeR-Owner-2026"),
            new ClientAccount("cakerbakers-cashier", "Cashier", CLIENT_CASHIER_EMAIL, "CakeR-Cashier-2026"),
            new ClientAccount("cakerbakers-accounts", "Accountant", CLIENT_ACCOUNTS_EMAIL, "CakeR-Accounts-2026"));

    /** The sample sign-ins {@code app.demo.sample-accounts} can name. */
    public static final List<String> KEYS =
            List.of("operator", "admin", "cakerbakers-owner", "cakerbakers-cashier", "cakerbakers-accounts");

    /** The shared client demo keeps only the shop owner's sign-in. */
    public static final String DEFAULT_ENABLED = "cakerbakers-owner";

    /** Parses {@code app.demo.sample-accounts}: a comma list of {@link #KEYS}; empty enables none. */
    public static Set<String> enabled(String list) {
        var result = new LinkedHashSet<String>();
        for (String part : (list == null ? "" : list).split(",")) {
            String key = part.strip().toLowerCase(Locale.ROOT);
            if (key.isEmpty()) continue;
            if (!KEYS.contains(key))
                throw new IllegalStateException(
                        "app.demo.sample-accounts names an unknown sample account '" + key + "'; use " + KEYS);
            result.add(key);
        }
        return Set.copyOf(result);
    }

    /** The client owner's committed supervisor PIN (the seed sets it; {@code pos.CakeRBakersDemoSeed#PIN}). */
    static final String CLIENT_PIN = "560731";

    private static final Pattern PIN = Pattern.compile("^[0-9]{6}$");

    /**
     * Start-up replacements of the committed sample passwords and PIN; null keeps the default. Validated here, so a bad
     * value stops the start with the property's name (never its value).
     */
    public record Overrides(String operator, String admin, String owner, String cashier, String accounts, String pin) {
        public static final Overrides NONE = new Overrides(null, null, null, null, null, null);

        public Overrides {
            operator = password("operator", operator);
            admin = password("admin", admin);
            owner = password("cakerbakers-owner", owner);
            cashier = password("cakerbakers-cashier", cashier);
            accounts = password("cakerbakers-accounts", accounts);
            pin = pin == null || pin.isBlank() ? null : pin.strip();
            if (pin != null && !validPin(pin))
                throw new IllegalStateException("app.demo.passwords.cakerbakers-pin must be 6 digits, not one repeated"
                        + " digit or a sequence");
        }

        private static boolean validPin(String pin) {
            return PIN.matcher(pin).matches()
                    && pin.chars().anyMatch(c -> c != pin.charAt(0))
                    && !"0123456789".contains(pin)
                    && !"9876543210".contains(pin);
        }

        private static String password(String name, String value) {
            if (value == null || value.isEmpty()) return null;
            if (value.length() < 12 || value.isBlank())
                throw new IllegalStateException("app.demo.passwords." + name
                        + " must be at least 12 characters (it replaces a published" + " sample password)");
            return value;
        }

        @Override
        public String toString() {
            return "Overrides[******]";
        }
    }

    private final Store s;
    private final PasswordEncoder passwords;
    private final String operatorPassword;
    private final String adminPassword;
    private final List<ClientAccount> clientAccounts;
    private final String pinOverride;
    private final Set<String> enabled;
    private final WorkspaceLookup workspaces;
    /** The accounts and sample password hashes set or confirmed at start, so the page's list needs no hashing. */
    private volatile List<String> operator;

    private volatile List<String> admin;

    /** Per client account, in {@link #CLIENT_ACCOUNTS} order: tenant, user id and hash, or null when missing. */
    private volatile List<List<String>> clients = List.of();

    public DemoAccounts(Store s, PasswordEncoder passwords) {
        this(s, passwords, Overrides.NONE, enabled(DEFAULT_ENABLED));
    }

    @Autowired
    DemoAccounts(
            Store s,
            PasswordEncoder passwords,
            @Value("${app.demo.passwords.operator:}") String operator,
            @Value("${app.demo.passwords.admin:}") String admin,
            @Value("${app.demo.passwords.cakerbakers-owner:}") String owner,
            @Value("${app.demo.passwords.cakerbakers-cashier:}") String cashier,
            @Value("${app.demo.passwords.cakerbakers-accounts:}") String accounts,
            @Value("${app.demo.passwords.cakerbakers-pin:}") String pin,
            @Value("${app.demo.sample-accounts:" + DEFAULT_ENABLED + "}") String sampleAccounts) {
        this(s, passwords, new Overrides(operator, admin, owner, cashier, accounts, pin), enabled(sampleAccounts));
    }

    public DemoAccounts(Store s, PasswordEncoder passwords, Overrides overrides, Set<String> enabled) {
        if (enabled.contains("operator") && overrides.operator() == null)
            throw new IllegalStateException("app.demo.sample-accounts lists operator, which also needs a private"
                    + " app.demo.passwords.operator: the committed super-admin password never works");
        this.s = s;
        this.passwords = passwords;
        this.workspaces = new WorkspaceLookup(s.db());
        this.enabled = Set.copyOf(enabled);
        this.operatorPassword = overrides.operator();
        this.adminPassword = overrides.admin() != null ? overrides.admin() : ADMIN_PASSWORD;
        var replaced = new String[] {overrides.owner(), overrides.cashier(), overrides.accounts()};
        var list = new ArrayList<ClientAccount>();
        for (int i = 0; i < CLIENT_ACCOUNTS.size(); i++) {
            var account = CLIENT_ACCOUNTS.get(i);
            list.add(
                    replaced[i] == null
                            ? account
                            : new ClientAccount(account.role(), account.label(), account.email(), replaced[i]));
        }
        this.clientAccounts = List.copyOf(list);
        this.pinOverride = overrides.pin();
    }

    /** The client owner's supervisor PIN: the start-up override, or the committed default. */
    public String clientPin() {
        return pinOverride != null ? pinOverride : CLIENT_PIN;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        apply(OperatorBootstrap.DEMO_ID, DemoPersonas.TENANT, DemoPersonas.ADMIN.id());
        applyClient();
    }

    /**
     * Sets the sample passwords of the {@value #CLIENT} users that exist; the client seed calls it again right after it
     * creates them. A password is written only when it differs or a change is forced, so a restart neither hashes again
     * nor ends sessions.
     */
    @Transactional
    public void applyClient() {
        var result = new ArrayList<List<String>>();
        for (int i = 0; i < clientAccounts.size(); i++) {
            int index = i;
            // MB-1c: each account is found by its sign-in name, then handled under its workspace's context.
            String workspace = workspaces.ofAccount(clientAccounts.get(i).email());
            result.add(workspace == null ? null : TenantContext.call(workspace, () -> applyClient(index)));
        }
        this.clients = java.util.Collections.unmodifiableList(result);
    }

    private List<String> applyClient(int i) {
        var account = clientAccounts.get(i);
        var rows = s.list("""
                SELECT u.id,u.tenant_id,u.password_hash,u.must_change_password
                FROM users u JOIN tenants t ON t.id=u.tenant_id
                WHERE lower(u.email)=? AND t.name=? AND t.demo AND u.active""", account.email(), CLIENT);
        if (rows.size() != 1) return null;
        var row = rows.getFirst();
        String tenant = String.valueOf(row.get("tenant_id"));
        String id = String.valueOf(row.get("id"));
        if (pinOverride != null && CLIENT_OWNER_EMAIL.equals(account.email())) applyPin(tenant, id);
        if (!enabled.contains(account.role())) {
            if (known(hash(row), CLIENT_ACCOUNTS.get(i).password(), account.password())) disableUser(tenant, id);
            return null;
        }
        String hash = hash(row);
        if (Boolean.TRUE.equals(row.get("must_change_password")) || !passwords.matches(account.password(), hash)) {
            hash = passwords.encode(account.password());
            s.db().update("""
                    UPDATE users
                    SET password_hash=?,must_change_password=false,password_changed_at=now(),updated_at=now()
                    WHERE tenant_id=? AND id=?""", hash, tenant, id);
        }
        return List.of(tenant, id, hash);
    }

    /**
     * Whether {@code hash} still opens with the committed or the overridden password. A sample sign-in that is not
     * enabled is disabled only then, so a database whose account never had (or no longer has) a sample password keeps
     * its session version, and a restart changes nothing.
     */
    private boolean known(String hash, String committed, String effective) {
        return passwords.matches(committed, hash)
                || (effective != null && !effective.equals(committed) && passwords.matches(effective, hash));
    }

    /** A sample sign-in that is not enabled: an unknown password, and its sessions end. */
    private void disableUser(String tenant, String id) {
        s.db().update("""
                UPDATE users
                SET password_hash=?,password_changed_at=now(),session_version=session_version+1,updated_at=now()
                WHERE tenant_id=? AND id=?""", passwords.encode(Store.id() + Store.id()), tenant, id);
    }

    /** An overridden owner PIN replaces the one the seed set (an existing demo database); before the seed, nothing. */
    private void applyPin(String tenant, String owner) {
        var pins = s.list("SELECT pin_hash FROM pos_manager_pins WHERE tenant_id=? AND user_id=?", tenant, owner);
        if (pins.isEmpty()
                || passwords.matches(pinOverride, String.valueOf(pins.getFirst().get("pin_hash")))) return;
        s.db().update(
                        "UPDATE pos_manager_pins SET pin_hash=?,set_at=now() WHERE tenant_id=? AND user_id=?",
                        passwords.encode(pinOverride),
                        tenant,
                        owner);
    }

    /**
     * Sets the sample sign-ins of the operator {@code operatorId} and the user {@code adminId} when they exist and are
     * enabled (session versions stay), and disables them otherwise. Runs at start, before any session.
     */
    void apply(String operatorId, String adminTenant, String adminId) {
        s.lockPlatform();
        this.operator = null;
        this.admin = null;
        var operator = s.list(
                "SELECT email,password_hash FROM platform_operators WHERE id=? AND retired_at IS NULL", operatorId);
        if (!operator.isEmpty() && !enabled.contains("operator")) {
            if (known(hash(operator.getFirst()), OPERATOR_PASSWORD, operatorPassword))
                s.db().update("""
                    UPDATE platform_operators
                    SET password_hash=?,password_changed_at=now(),session_version=session_version+1,updated_at=now()
                    WHERE id=?""", passwords.encode(Store.id() + Store.id()), operatorId);
        } else if (!operator.isEmpty()) {
            String hash = hash(operator.getFirst());
            if (!OPERATOR_EMAIL.equals(operator.getFirst().get("email"))
                    || !passwords.matches(operatorPassword, hash)) {
                hash = passwords.encode(operatorPassword);
                s.db().update("""
                        UPDATE platform_operators
                        SET email=?,password_hash=?,password_changed_at=now(),updated_at=now()
                        WHERE id=?""", OPERATOR_EMAIL, hash, operatorId);
            }
            this.operator = List.of(operatorId, hash);
        }
        this.admin = TenantContext.call(adminTenant, () -> applyAdmin(adminTenant, adminId));
    }

    private List<String> applyAdmin(String adminTenant, String adminId) {
        var admin = s.list(
                "SELECT password_hash,must_change_password FROM users WHERE tenant_id=? AND id=?",
                adminTenant,
                adminId);
        if (admin.isEmpty()) return null;
        if (!enabled.contains("admin")) {
            if (known(hash(admin.getFirst()), ADMIN_PASSWORD, adminPassword)) disableUser(adminTenant, adminId);
            return null;
        } else {
            String hash = hash(admin.getFirst());
            if (Boolean.TRUE.equals(admin.getFirst().get("must_change_password"))
                    || !passwords.matches(adminPassword, hash)) {
                hash = passwords.encode(adminPassword);
                s.db().update("""
                        UPDATE users
                        SET password_hash=?,must_change_password=false,password_changed_at=now(),updated_at=now()
                        WHERE tenant_id=? AND id=?""", hash, adminTenant, adminId);
            }
            return List.of(adminTenant, adminId, hash);
        }
    }

    private static String hash(Map<String, Object> row) {
        return String.valueOf(row.get("password_hash"));
    }

    /**
     * The sign-in page's list: the sample accounts that are active and still hold the password set at start (someone
     * may change it in the demo). Compares stored hashes only, so the unauthenticated config route does no hashing.
     */
    public List<Map<String, String>> describe() {
        var accounts = new ArrayList<Map<String, String>>();
        var op = operator;
        if (op != null
                && !s.list(
                                "SELECT 1 FROM platform_operators WHERE id=? AND email=? AND password_hash=? AND active AND retired_at IS NULL",
                                op.get(0),
                                OPERATOR_EMAIL,
                                op.get(1))
                        .isEmpty())
            accounts.add(account("platform", "Super admin (platform operator)", OPERATOR_EMAIL, operatorPassword));
        var user = admin;
        if (user != null) {
            // MB-1c: before sign-in, under the context of the workspace recorded at start.
            var rows = TenantContext.call(
                    user.get(0),
                    () -> s.list(
                            "SELECT email FROM users WHERE tenant_id=? AND id=? AND password_hash=? AND active",
                            user.get(0),
                            user.get(1),
                            user.get(2)));
            if (!rows.isEmpty())
                accounts.add(account(
                        "admin",
                        "Workspace administrator",
                        String.valueOf(rows.getFirst().get("email")),
                        adminPassword));
        }
        var client = clients;
        for (int i = 0; i < client.size(); i++) {
            var seeded = client.get(i);
            if (seeded == null
                    || TenantContext.call(
                                    seeded.get(0),
                                    () -> s.list(
                                            "SELECT 1 FROM users WHERE tenant_id=? AND id=? AND password_hash=? AND active",
                                            seeded.get(0),
                                            seeded.get(1),
                                            seeded.get(2)))
                            .isEmpty()) continue;
            var sample = clientAccounts.get(i);
            var account = account(sample.role(), sample.label(), sample.email(), sample.password());
            account.put("client", CLIENT);
            accounts.add(account);
        }
        return accounts;
    }

    private static LinkedHashMap<String, String> account(String role, String label, String email, String password) {
        var m = new LinkedHashMap<String, String>();
        m.put("role", role);
        m.put("label", label);
        m.put("email", email);
        m.put("password", password);
        return m;
    }
}
