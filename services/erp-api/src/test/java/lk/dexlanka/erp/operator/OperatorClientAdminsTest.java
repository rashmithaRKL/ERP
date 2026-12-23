package lk.dexlanka.erp.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.OperatorFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

/**
 * V114 (MB-0i): the operator's management of a client workspace's administrators ({@link ClientAdmins}): metadata only,
 * links instead of passwords, step-up, idempotency, seat limit, both audit trails, and the same 404 for every target
 * the operator may not touch. The console boundary and step-up attack tests are in {@code
 * platform.OperatorHardeningTest}.
 */
class OperatorClientAdminsTest extends IntegrationTestBase {
    static final String CONSOLE = "/api/operator";
    static final Map<String, String> REASON = Map.of("reason", "Customer asked by phone, ticket 42");
    static final String PASSWORD = "client-admin-password-1";

    MockHttpSession operator;

    @BeforeEach
    void signInOperator() {
        operator = OperatorFixture.session(s.db(), OperatorFixture.operator(s.db(), "unused"));
    }

    @Test
    void theOperatorAddsAndManagesAdministratorsWithoutEverHandlingTheirPasswords() throws Exception {
        String tenant = provision("STANDARD");
        String admins = CONSOLE + "/workspaces/" + tenant + "/admins";

        var listed = json(mvc.perform(get(admins).session(operator))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.workspaceId").value(tenant))
                .andExpect(jsonPath("$.workspaceStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].firstAdmin").value(true))
                .andExpect(jsonPath("$.rows[0].status").value("PENDING_ACTIVATION")));
        @SuppressWarnings("unchecked")
        var row = ((List<Map<String, Object>>) listed.get("rows")).getFirst();
        assertThat(row.keySet())
                .containsExactly(
                        "id",
                        "name",
                        "email",
                        "status",
                        "firstAdmin",
                        "mfaEnabled",
                        "locked",
                        "lockedUntil",
                        "lastSignInAt",
                        "createdAt",
                        "activationExpiresAt");

        // Add: inactive until the link is used; the replay answers the stored result without the link.
        String email = id() + "@example.test";
        var body = Map.of(
                "name", "Second administrator", "email", email.toUpperCase(Locale.ROOT), "reason", "New site manager");
        String key = id();
        var added = json(mvc.perform(commandRequest(admins, body, key).session(operator))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("PENDING_ACTIVATION"))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.activation.path").isString()));
        String user = str(added, "id");
        mvc.perform(commandRequest(admins, body, key).session(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user))
                .andExpect(jsonPath("$.activation").isEmpty());
        mvc.perform(commandRequest(admins, Map.of("name", "Other", "email", email, "reason", "Different body"), key)
                        .session(operator))
                .andExpect(status().isConflict());
        mvc.perform(post(admins)
                        .with(csrf())
                        .session(operator)
                        .contentType("application/json")
                        .content(toJson(body)))
                .andExpect(status().isBadRequest());
        command(operator, admins, Map.of("name", "Duplicate", "email", email, "reason", "Same address again"))
                .andExpect(status().isConflict());
        assertThat(row("SELECT role,active,must_change_password FROM users WHERE id=?", user))
                .containsEntry("role", "ADMIN")
                .containsEntry("active", true)
                .containsEntry("must_change_password", true);
        signIn(email, "anything-at-all-123").andExpect(status().isUnauthorized());

        // The administrator sets their own password with the link.
        activate(token(added), PASSWORD).andExpect(status().isNoContent());
        var adminSession = login(email, PASSWORD);
        mvc.perform(get("/api/state").session(adminSession)).andExpect(status().isOk());
        mvc.perform(get(admins).session(operator))
                .andExpect(jsonPath("$.rows[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$.rows[1].activationExpiresAt").isEmpty());
        command(operator, admins + "/" + user + "/activation-link", REASON).andExpect(status().isConflict());

        // Disable ends their sessions; enable lets them back in.
        command(operator, admins + "/" + user + "/disable", REASON)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));
        mvc.perform(get("/api/state").session(adminSession)).andExpect(status().isUnauthorized());
        signIn(email, PASSWORD).andExpect(status().isUnauthorized());
        command(operator, admins + "/" + user + "/disable", REASON).andExpect(status().isConflict());
        command(operator, admins + "/" + user + "/reset-password", REASON).andExpect(status().isConflict());
        command(operator, admins + "/" + user + "/enable", REASON)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        command(operator, admins + "/" + user + "/enable", REASON).andExpect(status().isConflict());
        adminSession = login(email, PASSWORD);

        // A forced password reset: the old password and sessions stop; a new link sets the next one.
        var reset = json(command(operator, admins + "/" + user + "/reset-password", REASON)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_ACTIVATION")));
        mvc.perform(get("/api/state").session(adminSession)).andExpect(status().isUnauthorized());
        signIn(email, PASSWORD).andExpect(status().isUnauthorized());
        var again = json(command(operator, admins + "/" + user + "/activation-link", REASON)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activation.path").isString()));
        activate(token(reset), "replaced-link-password-1").andExpect(status().isBadRequest());
        activate(token(again), "second-own-password-1").andExpect(status().isNoContent());
        login(email, "second-own-password-1");

        // Two-step sign-in reset and unlock.
        update("UPDATE users SET mfa_secret='planted',mfa_enabled_at=now() WHERE tenant_id=? AND id=?", tenant, user);
        update(
                "INSERT INTO mfa_recovery_codes(id,tenant_id,user_id,code_hash) VALUES(?,?,?,'planted')",
                id(),
                tenant,
                user);
        command(operator, admins + "/" + user + "/reset-mfa", REASON)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnabled").value(false));
        assertThat(count("SELECT count(*) FROM mfa_recovery_codes WHERE user_id=?", user))
                .isZero();
        command(operator, admins + "/" + user + "/reset-mfa", REASON).andExpect(status().isConflict());
        update(
                "INSERT INTO sign_in_lockouts(account,failures,locked_at,locked_until) VALUES(?,5,now(),now()+interval '15 minutes')",
                email);
        mvc.perform(get(admins).session(operator))
                .andExpect(jsonPath("$.rows[1].locked").value(true));
        command(operator, admins + "/" + user + "/unlock", REASON)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(false))
                .andExpect(jsonPath("$.wasLocked").value(true));
        login(email, "second-own-password-1");

        // Both audit trails, with before and after; never a password, hash or token.
        for (String action : List.of(
                "WORKSPACE_ADMIN_ADDED",
                "WORKSPACE_ADMIN_DISABLED",
                "WORKSPACE_ADMIN_ENABLED",
                "WORKSPACE_ADMIN_PASSWORD_RESET",
                "WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED",
                "WORKSPACE_ADMIN_MFA_RESET",
                "WORKSPACE_ADMIN_UNLOCKED")) {
            assertThat(count(
                            "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action=? AND operator_id IS NOT NULL",
                            tenant,
                            action))
                    .as(action)
                    .isPositive();
            assertThat(count(
                            "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action=? AND actor LIKE '%(service provider)'",
                            tenant, action))
                    .as(action)
                    .isPositive();
        }
        assertThat(row(
                        "SELECT changes::text AS c FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_ADMIN_DISABLED'",
                        tenant))
                .extractingByKey("c")
                .asString()
                .contains("\"status\": \"ACTIVE\"")
                .contains("\"status\": \"DISABLED\"");
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND (detail ~ 'token=|\\$2[aby]\\$' OR changes::text ~ 'token=|\\$2[aby]\\$')",
                        tenant))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_ADMINS_VIEWED'",
                        tenant))
                .isPositive();
    }

    @Test
    void everyTargetTheOperatorMayNotTouchIsTheSameNotFound() throws Exception {
        String tenant = provision("STANDARD");
        String other = createTenant("Someone else's workspace").id();
        String strangerAdmin = createUser(other, "ADMIN").id();
        String planner = createUser(tenant, "PLANNER").id();
        String admins = CONSOLE + "/workspaces/" + tenant + "/admins";

        notFound(mvc.perform(get(CONSOLE + "/workspaces/" + id() + "/admins").session(operator)));
        notFound(command(operator, CONSOLE + "/workspaces/" + id() + "/admins", newAdmin()));
        for (String user : List.of(id(), strangerAdmin, planner)) {
            for (String action :
                    List.of("disable", "enable", "reset-password", "reset-mfa", "unlock", "activation-link")) {
                notFound(command(operator, admins + "/" + user + "/" + action, REASON));
            }
        }
        assertThat(row("SELECT active FROM users WHERE id=?", planner)).containsEntry("active", true);
        // Reasons are required (5-400 characters) and validated before anything happens.
        command(operator, admins + "/" + planner + "/disable", Map.of("reason", "no"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void addingNeedsAFreeSeatAndAnActiveWorkspace() throws Exception {
        String plan = "SEATS_" + id().substring(0, 8).toUpperCase(Locale.ROOT);
        var body = new LinkedHashMap<String, Object>();
        body.put("code", plan);
        body.put("name", "Two seats");
        // V113: a plan satisfies the module requirements (sales and procurement needs inventory).
        body.put("modules", List.of("INVENTORY", "SALES_PROCUREMENT"));
        body.put("seatLimit", 2);
        body.put("active", true);
        command(operator, CONSOLE + "/plans", body).andExpect(status().isOk());
        String tenant = provision(plan);
        String admins = CONSOLE + "/workspaces/" + tenant + "/admins";

        var second = json(command(operator, admins, newAdmin()).andExpect(status().isOk()));
        command(operator, admins, newAdmin())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("active users")));
        command(operator, admins + "/" + str(second, "id") + "/disable", REASON).andExpect(status().isOk());
        command(operator, admins, newAdmin()).andExpect(status().isOk());
        command(operator, admins + "/" + str(second, "id") + "/enable", REASON).andExpect(status().isConflict());

        command(operator, CONSOLE + "/workspaces/" + tenant + "/suspend", REASON)
                .andExpect(status().isOk());
        command(operator, admins, newAdmin()).andExpect(status().isConflict());
        mvc.perform(get(admins).session(operator))
                .andExpect(jsonPath("$.workspaceStatus").value("SUSPENDED"));
    }

    // ------------------------------------------------------------------ helpers

    private String provision(String plan) throws Exception {
        var body = Map.of(
                "name",
                "Client admins workspace",
                "currency",
                "LKR",
                "taxRegime",
                "LK",
                "planCode",
                plan,
                "adminName",
                "Initial administrator",
                "adminEmail",
                id() + "@example.test");
        return str(json(command(operator, CONSOLE + "/workspaces", body).andExpect(status().isOk())), "id");
    }

    private static Map<String, String> newAdmin() {
        return Map.of(
                "name", "Another administrator", "email", id() + "@example.test", "reason", "Extra administrator");
    }

    private static void notFound(ResultActions result) throws Exception {
        result.andExpect(status().isNotFound()).andExpect(jsonPath("$.detail").value("Not found"));
    }

    @SuppressWarnings("unchecked")
    private static String token(Map<String, Object> response) {
        String path = str((Map<String, Object>) response.get("activation"), "path");
        assertThat(path).startsWith("/activate#token=");
        return path.substring("/activate#token=".length());
    }

    private ResultActions activate(String token, String password) throws Exception {
        return mvc.perform(post("/api/auth/activation")
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(address());
                    return r;
                })
                .contentType("application/json")
                .content(toJson(Map.of("token", token, "password", password))));
    }

    private ResultActions signIn(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login")
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(address());
                    return r;
                })
                .param("email", email)
                .param("password", password));
    }

    private static String address() {
        var random = ThreadLocalRandom.current();
        return "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
    }
}
