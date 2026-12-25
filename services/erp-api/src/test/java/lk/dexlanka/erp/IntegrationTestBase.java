package lk.dexlanka.erp;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import javax.sql.DataSource;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.ErpUser;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContextDataSource;
import lk.dexlanka.erp.platform.TenantContextTesting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

/**
 * Base class for API integration tests: the full Spring context on a real embedded PostgreSQL ({@code test} profile,
 * Flyway migrations applied, no demo data). All subclasses share one cached context and database, so every test must
 * create its own tenant ({@link #createTenant()}) and never assume an empty table.
 *
 * <p>Put feature tests in the feature's package under {@code src/test/java} (e.g. {@code lk.dexlanka.erp.maintenance})
 * so they can reach package-private services, and keep the class annotations here unchanged: a subclass that adds
 * {@code @SpringBootTest} properties, profiles or {@code @MockBean}s starts a second context and a second database.
 *
 * <p>MB-1b: {@link #s} connects as the least-privilege runtime role, exactly like the deployed API ({@link TestDatabase}).
 * Test-only work it may not do goes through {@link #owner()}, {@link #scratchSchema(String)} or
 * {@link #withTriggersOff(Consumer)}.
 *
 * <p>MB-1c: the application runs under row-level security: a request sees the signed-in user's workspace, a service
 * call the workspace of the {@link Actor} it is given. The test's own SQL ({@link #update}, {@link #row}, {@link #rows},
 * {@link #count}, {@link #decimal}, {@link #db()}) runs as the fixture role and sees every workspace.
 */
@SpringBootTest(
        properties = {
            "app.bootstrap-email=test@example.test",
            "app.bootstrap-password=only-for-isolated-tests-123",
            "server.servlet.session.cookie.secure=false"
        })
@ActiveProfiles("test")
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {
    @Autowired
    protected Store s;

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected PasswordEncoder passwords;

    private TestDatabase.Access database;

    private JdbcTemplate fixtures;

    private AutoCloseable workspaceScope;

    @Autowired
    void testDatabase(TestDatabase.Access database) {
        this.database = database;
        this.fixtures = new JdbcTemplate(new TenantContextDataSource(database.fixtures()));
    }

    @BeforeEach
    void openTestWorkspace() {
        var workspace = getClass().getAnnotation(InWorkspace.class);
        if (workspace != null) workspaceScope = TenantContextTesting.open(workspace.value());
    }

    @AfterEach
    void closeTestWorkspace() throws Exception {
        if (workspaceScope != null) workspaceScope.close();
        workspaceScope = null;
    }

    /** A tenant with the plant/warehouse shape that every command expects (one plant, one RAW, one FINISHED). */
    public record TestTenant(String id, String plant, String rawWarehouse, String finishedWarehouse) {}

    // ------------------------------------------------------------------ values

    protected static String id() {
        return Store.id();
    }

    protected static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    protected static BigDecimal dec(Object value) {
        return Store.dec(value);
    }

    protected static String str(Map<String, ?> row, String key) {
        return Store.str(row, key);
    }

    // ------------------------------------------------------------------ fixtures

    protected TestTenant createTenant() {
        return createTenant("Integration fixture");
    }

    protected TestTenant createTenant(String name) {
        String tenant = id();
        String plant = id();
        String raw = id();
        String finished = id();
        update("INSERT INTO tenants(id,name) VALUES(?,?)", tenant, name);
        update("INSERT INTO factories(id,tenant_id,name,location) VALUES(?,?,'Test plant','Test')", plant, tenant);
        update(
                "INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES(?,?,?,'Raw','RAW'),(?,?,?,'Finished','FINISHED')",
                raw,
                tenant,
                plant,
                finished,
                tenant,
                plant);
        return new TestTenant(tenant, plant, raw, finished);
    }

    /** A user that cannot sign in by password; use it directly in service calls or with {@link #as(Actor)}. */
    protected Actor createUser(String tenant, String role) {
        String uid = id();
        String email = uid + "@example.test";
        update(
                "INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES(?,?,?,?,'unused',?)",
                uid,
                tenant,
                email,
                role,
                role);
        return new Actor(uid, tenant, email, role, role);
    }

    /** A user with a real bcrypt password, for {@link #login(String, String)} through the form-login endpoint. */
    protected Actor createUser(String tenant, String role, String password) {
        String uid = id();
        String email = uid + "@example.test";
        update(
                "INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES(?,?,?,?,?,?)",
                uid,
                tenant,
                email,
                role,
                passwords.encode(password),
                role);
        return new Actor(uid, tenant, email, role, role);
    }

    /**
     * A quality-released opening lot of a raw-material/packaging item, posted through the real stock ledger and journal
     * (RAW_INVENTORY / OPENING_EQUITY). Returns the lot id.
     */
    protected String openingStock(Actor admin, String item, String warehouse, String quantity, String unitCost) {
        String lot = id();
        update(
                "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost) VALUES(?,?,?,?,?,'RELEASED','OPENING','TEST',?)",
                lot,
                admin.tenant(),
                "OPENING-" + lot.substring(0, 8),
                item,
                warehouse,
                bd(unitCost));
        BigDecimal value = s.ledger(admin, lot, bd(quantity), "OPENING", "TEST_OPENING");
        s.journal(admin, "OPENING", "Test opening", "RAW_INVENTORY", "OPENING_EQUITY", value);
        return lot;
    }

    // ------------------------------------------------------------------ HTTP

    /** Authenticates one MockMvc request as {@code actor} (no password or session needed). */
    protected static RequestPostProcessor as(Actor actor) {
        return user(new ErpUser(actor, "unused"));
    }

    /**
     * Signs in through {@code POST /api/auth/login} and returns the authenticated session. Each sign-in comes from its
     * own client address: the per-address limit of {@code LoginRateLimit} (10 per minute, per process) is shared by
     * every test class in the cached context, so tests that sign in from one address would refuse each other with 429.
     */
    protected MockHttpSession login(String email, String password) throws Exception {
        var random = ThreadLocalRandom.current();
        String address = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .with(request -> {
                            request.setRemoteAddr(address);
                            return request;
                        })
                        .param("email", email)
                        .param("password", password))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    /** A JSON write command with a valid CSRF token and a fresh {@code Idempotency-Key}; add authentication yourself. */
    protected MockHttpServletRequestBuilder commandRequest(String path, Object body) {
        return commandRequest(path, body, id());
    }

    protected MockHttpServletRequestBuilder commandRequest(String path, Object body, String idempotencyKey) {
        var request = post(path).with(csrf()).header("Idempotency-Key", idempotencyKey);
        if (body != null) request.contentType("application/json").content(toJson(body));
        return request;
    }

    /** Posts {@code body} (a command record, a Map, or null) to {@code path} as {@code actor}. */
    protected ResultActions command(Actor actor, String path, Object body) throws Exception {
        return mvc.perform(commandRequest(path, body).with(as(actor)));
    }

    protected ResultActions command(Actor actor, String path, Object body, String idempotencyKey) throws Exception {
        return mvc.perform(commandRequest(path, body, idempotencyKey).with(as(actor)));
    }

    protected ResultActions command(MockHttpSession session, String path, Object body) throws Exception {
        return mvc.perform(commandRequest(path, body).session(session));
    }

    protected ResultActions query(Actor actor, String path) throws Exception {
        return mvc.perform(get(path).with(as(actor)));
    }

    protected String toJson(Object value) {
        return s.encode(value);
    }

    /** The response body of a JSON object endpoint. */
    protected Map<String, Object> json(ResultActions result) throws Exception {
        return s.decode(result.andReturn().getResponse().getContentAsString());
    }

    // ------------------------------------------------------------------ database

    /**
     * MB-1c: the test's own SQL (fixtures and assertions) runs as the test-only fixture role, which has the runtime
     * role's privileges but is not subject to row-level security, so it sees and writes every workspace. The code under
     * test still runs as the runtime role under row-level security ({@link #s}, services, MockMvc). Use {@code db()}
     * where a test used to write {@code s.db()}. A view runs as its owner on the embedded PostgreSQL 14, which row-level
     * security covers: read {@code machine_downtime} and the other views inside a workspace context.
     *
     * <p>Inside a Spring transaction the SQL joins that transaction instead (the application's connection, so a rollback
     * still undoes it) and is then subject to row-level security: open a workspace context first ({@code
     * TenantContext.run}, or {@link InWorkspace} on the class).
     */
    protected JdbcTemplate db() {
        return TransactionSynchronizationManager.isActualTransactionActive() ? s.db() : fixtures;
    }

    protected int update(String sql, Object... args) {
        return db().update(sql, args);
    }

    /** Exactly one row (404 {@code ResponseStatusException} when none). */
    protected Map<String, Object> row(String sql, Object... args) {
        var rows = rows(sql, args);
        if (rows.isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found in your organization");
        return rows.getFirst();
    }

    protected List<Map<String, Object>> rows(String sql, Object... args) {
        return db().queryForList(sql, args);
    }

    protected long count(String sql, Object... args) {
        return db().queryForObject(sql, Long.class, args);
    }

    protected BigDecimal decimal(String sql, Object... args) {
        return db().queryForObject(sql, BigDecimal.class, args);
    }

    // ------------------------------------------------------------------ test-only roles (MB-1b)

    /** Test-only: the migration role (schema owner) that migrated this database. Never the API's connection. */
    protected JdbcTemplate owner() {
        return new JdbcTemplate(database.owner());
    }

    /** Test-only: the migration role and superuser connections, for helpers outside this class hierarchy. */
    protected TestDatabase.Access testDatabase() {
        return database;
    }

    /**
     * Test-only: an empty scratch schema owned by the migration role, where the tables and sequences the migrations
     * create are granted to the runtime role (as the afterMigrate callback does for {@code public}), so {@link #row},
     * {@link #count} and {@link #update} work on them. Returns the migration role's data source for Flyway, which
     * migrates as the deploy step does. Idempotent (a test may migrate in steps); remove with {@link #dropScratchSchema}.
     */
    protected DataSource scratchSchema(String schema) {
        return database.scratchSchema(schema);
    }

    protected void dropScratchSchema(String schema) {
        database.dropScratchSchema(schema);
    }

    /** Test-only: the embedded cluster's superuser, connected to the test database (role set-up checks only). */
    protected JdbcTemplate superuser() {
        return new JdbcTemplate(database.superuser());
    }

    /**
     * Test-only: runs {@code work} in one transaction on the superuser's connection with triggers and foreign-key
     * checks off ({@code session_replication_role = replica}), to plant data the API and the database rules never
     * accept or to remove a demo tenant. The runtime role cannot switch them off, by design.
     */
    protected void withTriggersOff(Consumer<JdbcTemplate> work) {
        database.withTriggersOff(work);
    }

    /**
     * Test-only: runs {@code work} as the migration role in one transaction that is always rolled back, for owner-only
     * statements that must not change the shared database (a TRUNCATE the guard triggers are expected to refuse).
     */
    protected void asOwnerRolledBack(Consumer<JdbcTemplate> work) {
        database.asOwnerRolledBack(work);
    }

    /**
     * Test-only: deletes every row of {@code tenant} (each base table with a {@code tenant_id}) and the tenant, with
     * the append-only triggers off ({@link #withTriggersOff}). Production code never deletes ledger rows.
     */
    protected void removeTenant(String tenant) {
        withTriggersOff(db -> {
            for (var table : db.queryForList(
                    "SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name WHERE c.table_schema=current_schema() AND c.column_name='tenant_id' AND t.table_type='BASE TABLE'",
                    String.class)) {
                db.update("DELETE FROM " + table + " WHERE tenant_id=?", tenant);
            }
            // V129: the sign-in register and links name the workspace, and a person left without any membership is
            // removed with it, so a later seed can create the same address again.
            db.update("DELETE FROM person_sessions WHERE workspace_id=?", tenant);
            db.update("DELETE FROM person_tokens WHERE workspace_id=?", tenant);
            db.update("UPDATE persons SET last_workspace_id=NULL WHERE last_workspace_id=?", tenant);
            String orphans =
                    "SELECT p.id FROM persons p WHERE NOT EXISTS (SELECT 1 FROM users u WHERE u.person_id=p.id)";
            for (String table : new String[] {"person_sessions", "person_tokens", "person_recovery_codes"})
                db.update("DELETE FROM " + table + " WHERE person_id IN (" + orphans + ")");
            db.update("DELETE FROM persons WHERE id IN (" + orphans + ")");
            db.update("DELETE FROM tenants WHERE id=?", tenant);
        });
    }
}
