package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.ResultActions;

class ProvisioningIntegrationTest extends IntegrationTestBase {
    private static final String PASSWORD = "test-only-provisioning-password";
    private static final String PREFIX = "/api/operator";
    private static final Map<String, String> REASON = Map.of("reason", "Approved service request");

    @Autowired
    OperatorMfaService mfa;

    @Test
    void productionOperatorMustEnrollAndThenVerifyAndNeverReachesTenantControllers() throws Exception {
        var op = createOperator(passwords.encode(PASSWORD));
        var fakeDemo = operatorSession(op);
        fakeDemo.removeAttribute(OperatorMfaService.VERIFIED);
        fakeDemo.setAttribute(OperatorMfaService.DEMO_PERSONA, "platform");
        read(fakeDemo, PREFIX + "/plans").andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/demo").with(csrf()).param("role", "platform"))
                .andExpect(status().isNotFound());

        var session = login(op.email(), PASSWORD);
        read(session, "/api/auth/me")
                .andExpect(jsonPath("$.kind").value("OPERATOR"))
                .andExpect(jsonPath("$.tenant.id").isEmpty())
                .andExpect(jsonPath("$.mfaSetupRequired").value(true));
        read(session, PREFIX + "/plans")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_SETUP_REQUIRED"));
        long time = System.currentTimeMillis();
        mfa.clock(() -> time);
        try {
            String secret =
                    str(json(command(session, "/api/auth/mfa/setup", Map.of()).andExpect(status().isOk())), "secret");
            String code = Totp.code(secret, time / 1000 / Totp.STEP_SECONDS);
            var enrolled =
                    json(command(session, "/api/auth/mfa/enable", Map.of("currentPassword", PASSWORD, "code", code))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.recoveryCodes.length()").value(10)));
            String recovery =
                    ((List<?>) enrolled.get("recoveryCodes")).getFirst().toString();
            read(session, PREFIX + "/plans").andExpect(status().isOk());
            command(session, "/api/auth/mfa/disable", Map.of("currentPassword", PASSWORD, "code", code))
                    .andExpect(status().isConflict());

            var fresh = login(op.email(), PASSWORD);
            read(fresh, "/api/auth/me").andExpect(jsonPath("$.mfaPending").value(true));
            read(fresh, PREFIX + "/plans")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("MFA_REQUIRED"));
            command(fresh, "/api/auth/mfa/verify", Map.of("code", code)).andExpect(status().isConflict());
            command(fresh, "/api/auth/mfa/verify", Map.of("code", recovery)).andExpect(status().isOk());
            read(fresh, PREFIX + "/plans").andExpect(status().isOk());
            for (String path : List.of(
                    "/api/state",
                    "/api/items",
                    "/api/tax/codes",
                    "/api/admin/users",
                    "/api/licence",
                    "/api/admin/backups",
                    "/api/telemetry/observations",
                    "/api/receivables/invoices")) {
                read(fresh, path)
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("OPERATOR_FORBIDDEN"));
            }
        } finally {
            mfa.clock(null);
        }

        var admin = createUser(createTenant().id(), "ADMIN");
        for (String path : List.of("/plans", "/workspaces", "/workspaces/" + admin.tenant(), "/audit")) {
            query(admin, PREFIX + path)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("OPERATOR_ONLY"));
        }
        command(admin, PREFIX + "/workspaces", Map.of()).andExpect(status().isForbidden());
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE operator_id=? AND action='OPERATOR_SIGNED_IN'",
                        op.id()))
                .isEqualTo(1);
    }

    @Test
    void provisionSeedsTheWorkspaceOnceAndFirstAdminLinksStopPermanentlyAfterClaim() throws Exception {
        var session = operatorSession(createOperator("unused"));
        var body = provisionBody("STANDARD");
        String key = id();
        var created = json(
                mvc.perform(commandRequest(PREFIX + "/workspaces", body, key).session(session))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.temporaryPassword").doesNotExist())
                        .andExpect(jsonPath("$.activation.path").isString()));
        String tenant = str(created, "id");
        String adminId = str(created, "adminId");
        String adminEmail = str(created, "adminEmail");
        String token = token(created);
        mvc.perform(commandRequest(PREFIX + "/workspaces", body, key).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(tenant))
                .andExpect(jsonPath("$.activation").isEmpty());
        mvc.perform(commandRequest(PREFIX + "/workspaces", provisionBody("STANDARD"), key)
                        .session(session))
                .andExpect(status().isConflict());
        command(session, PREFIX + "/workspaces", body).andExpect(status().isConflict());
        assertThat(count("SELECT count(*) FROM tenants WHERE first_admin_id=?", adminId))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM factories WHERE tenant_id=?", tenant))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM warehouses WHERE tenant_id=?", tenant))
                .isEqualTo(2);
        assertThat(count("SELECT count(*) FROM gl_accounts WHERE tenant_id=?", tenant))
                .isPositive();
        assertThat(row("SELECT tax_regime,currency FROM tenants WHERE id=?", tenant))
                .containsEntry("tax_regime", "LK")
                .containsEntry("currency", "LKR");
        assertThat(row("SELECT role,must_change_password FROM users WHERE tenant_id=? AND id=?", tenant, adminId))
                .containsEntry("role", "ADMIN")
                .containsEntry("must_change_password", true);
        assertThat(str(
                        row("SELECT response::text FROM platform_idempotency_keys WHERE request_key=?", key),
                        "response"))
                .doesNotContain(token);
        var stranger = createUser(createTenant().id(), "ADMIN");
        command(stranger, "/api/admin/users/" + adminId + "/reset-password", Map.of())
                .andExpect(status().isNotFound());

        // A workspace provisioned before V97 may still have an unclaimed temporary password: a new link replaces it
        // and ends the sessions it opened.
        update("UPDATE users SET password_hash=? WHERE id=?", passwords.encode("legacy-temporary-password"), adminId);
        var legacy = login(adminEmail, "legacy-temporary-password");
        read(legacy, "/api/state")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        String link = PREFIX + "/workspaces/" + tenant + "/activation-link";
        String linkKey = id();
        var reissued = json(mvc.perform(commandRequest(link, REASON, linkKey).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.adminEmail").value(adminEmail))
                .andExpect(jsonPath("$.temporaryPassword").doesNotExist()));
        mvc.perform(commandRequest(link, REASON, linkKey).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activation").isEmpty());
        read(legacy, "/api/auth/me").andExpect(status().isUnauthorized());
        loginAttempt(adminEmail, "legacy-temporary-password").andExpect(status().isUnauthorized());
        activation("/api/auth/activation/check", Map.of("token", token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACTIVATION_INVALID"));
        activation("/api/auth/activation", Map.of("token", token(reissued), "password", PASSWORD))
                .andExpect(status().isNoContent());
        read(login(adminEmail, PASSWORD), "/api/state").andExpect(status().isOk());
        var colleague = createUser(tenant, "ADMIN");
        command(colleague, "/api/admin/users/" + adminId + "/reset-password", Map.of())
                .andExpect(status().isOk());
        command(session, link, REASON).andExpect(status().isConflict());
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_PROVISIONED'",
                        tenant))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED'",
                        tenant))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED'",
                        tenant))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_ADMIN_ACTIVATED'",
                        tenant))
                .isEqualTo(1);
    }

    @Test
    void provisionedIndustryAndBrandingStayInTheClientsWorkspace() throws Exception {
        var operator = operatorSession(createOperator("unused"));
        read(operator, PREFIX + "/industry-packages")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code=='food-beverage')]").isNotEmpty());
        var body = new java.util.LinkedHashMap<>(provisionBody("STANDARD"));
        body.put("industryPackage", "food-beverage");
        var provisioned = json(command(operator, PREFIX + "/workspaces", body).andExpect(status().isOk()));
        String tenant = str(provisioned, "id");
        assertThat(row("SELECT package_code,source FROM industry_package_applications WHERE tenant_id=?", tenant))
                .containsEntry("package_code", "food-beverage")
                .containsEntry("source", "PROVISIONING");

        String branding = PREFIX + "/workspaces/" + tenant + "/branding";
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png);
        String logo = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png.toByteArray());
        command(operator, branding, Map.of("accentColor", "#168A80", "logo", logo))
                .andExpect(status().isOk());
        var client = createUser(tenant, "PLANNER");
        var other = createUser(createTenant().id(), "ADMIN");
        query(client, "/api/auth/me")
                .andExpect(jsonPath("$.branding.accentColor").value("#168a80"))
                .andExpect(jsonPath("$.branding.logo").value(logo));
        query(other, "/api/auth/me")
                .andExpect(jsonPath("$.branding.accentColor").isEmpty());
        query(other, branding).andExpect(status().isForbidden());
        command(client, "/api/admin/workspace-branding", Map.of()).andExpect(status().isForbidden());
        command(operator, branding, Map.of("logo", "data:image/svg+xml;base64,PHN2Zy8+"))
                .andExpect(status().isConflict());
        read(operator, branding).andExpect(jsonPath("$.accentColor").value("#168a80"));
        var clientAdmin = createUser(tenant, "ADMIN");
        command(clientAdmin, "/api/admin/workspace-branding", Map.of()).andExpect(status().isOk());
        query(client, "/api/auth/me").andExpect(jsonPath("$.branding.logo").isEmpty());
    }

    @Test
    void suspendBlocksSignInAndRevokesBothCheckedAndUncheckedSessions() throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN", PASSWORD);
        var checked = login(admin.email(), PASSWORD);
        var unchecked = login(admin.email(), PASSWORD);
        var operator = operatorSession(createOperator("unused"));
        String workspace = PREFIX + "/workspaces/" + admin.tenant();
        command(operator, workspace + "/suspend", REASON).andExpect(status().isOk());
        read(checked, "/api/state").andExpect(status().isUnauthorized());
        loginAttempt(admin.email(), PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_SUSPENDED"));
        command(operator, workspace + "/reactivate", REASON).andExpect(status().isOk());
        read(unchecked, "/api/state").andExpect(status().isUnauthorized());
        read(login(admin.email(), PASSWORD), "/api/state").andExpect(status().isOk());
    }

    @ParameterizedTest
    @CsvSource({
        "INVENTORY,/api/inventory/lots",
        "WAREHOUSE,/api/inventory/warehouses",
        "MANUFACTURING,/api/manufacturing/orders",
        "SALES_PROCUREMENT,/api/sales/orders",
        "QUALITY,/api/quality/ncrs",
        "MAINTENANCE,/api/maintenance/work-orders",
        "SCHEDULING_PERFORMANCE,/api/schedule",
        "FINANCE,/api/accounting/accounts",
        "ANALYTICS,/api/analytics/operations",
        "TELEMETRY,/api/telemetry/observations",
        "WORKFORCE,/api/workforce/employees"
    })
    void moduleEndpointsRejectUnentitledTenantUsers(String code, String path) throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN");
        assign(admin, "CORE", List.of(), null, null);
        query(admin, path)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"))
                .andExpect(jsonPath("$.module").value(code));
        // V113: the base (items, partners) stays open on a plan without optional modules.
        query(admin, "/api/items").andExpect(status().isOk());
        query(admin, "/api/partners").andExpect(status().isOk());
    }

    @Test
    void scheduledPlanHistorySeatLimitsAndReadOnlyTrialAreIndependentOfTheDefaultPlan() throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN");
        var planner = createUser(admin.tenant(), "PLANNER");
        var other = createUser(createTenant().id(), "ADMIN");
        var op = operatorSession(createOperator("unused"));
        String plan = planCode("LIMIT");
        savePlan(op, plan, List.of(), 2);
        String workspace = PREFIX + "/workspaces/" + admin.tenant();
        changePlan(op, workspace, plan, Store.today().plusDays(10).toString(), null)
                .andExpect(status().isOk());
        query(admin, "/api/auth/me")
                .andExpect(jsonPath("$.entitlements.plan.code").value("STANDARD"));
        changePlan(op, workspace, plan, Store.today().toString(), null).andExpect(status().isOk());
        read(op, workspace)
                .andExpect(jsonPath("$.history.length()").value(2))
                .andExpect(jsonPath("$.history[0].current").value(false))
                .andExpect(jsonPath("$.history[1].current").value(true));

        query(admin, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscription.attention.seatsFull").value(true))
                .andExpect(jsonPath("$.sales.length()").value(0))
                .andExpect(jsonPath("$.accounting").doesNotExist())
                .andExpect(jsonPath("$.qualityAlerts").doesNotExist());
        query(planner, "/api/state").andExpect(jsonPath("$.subscription").doesNotExist());
        query(other, "/api/auth/me")
                .andExpect(jsonPath("$.entitlements.plan.code").value("STANDARD"));
        query(other, "/api/sales/orders").andExpect(status().isOk());

        command(admin, "/api/users", newUser())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("Your plan includes 2 active users")));
        command(admin, "/api/admin/users/" + planner.id() + "/deactivate", null).andExpect(status().isOk());
        command(admin, "/api/users", newUser()).andExpect(status().isOk());
        command(admin, "/api/admin/users/" + planner.id() + "/reactivate", null).andExpect(status().isConflict());

        changePlan(op, workspace, plan, Store.today().toString(), Store.today().toString())
                .andExpect(status().isOk());
        query(admin, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscription.readOnly").value(true))
                .andExpect(jsonPath("$.subscription.attention.trialEnding").value(true));
        command(admin, "/api/items", Map.of())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
        command(admin, "/api/tax/calculate", Map.of()).andExpect(status().isBadRequest());
        query(other, "/api/state").andExpect(jsonPath("$.subscription.readOnly").value(false));
    }

    @Test
    void operatorWorkspaceAndAuditPagesHaveDistinctRowsAcrossPages() throws Exception {
        var session = operatorSession(createOperator("unused"));
        var one = json(command(session, PREFIX + "/workspaces", provisionBody("STANDARD"))
                .andExpect(status().isOk()));
        var two = json(command(session, PREFIX + "/workspaces", provisionBody("STANDARD"))
                .andExpect(status().isOk()));
        read(session, PREFIX + "/workspaces?limit=1")
                .andExpect(jsonPath("$.rows[0].id").value(two.get("id")))
                .andExpect(jsonPath("$.nextCursor").value(two.get("id")));
        read(session, PREFIX + "/workspaces?limit=1&cursor=" + two.get("id"))
                .andExpect(jsonPath("$.rows[0].id").value(one.get("id")));
        var firstAudit = json(read(session, PREFIX + "/audit?limit=1").andExpect(status().isOk()));
        var secondAudit = json(read(session, PREFIX + "/audit?limit=1&cursor=" + firstAudit.get("nextCursor"))
                .andExpect(status().isOk()));
        assertThat(firstAudit.get("rows")).isNotEqualTo(secondAudit.get("rows"));
    }

    private MockHttpSession operatorSession(Operator op) {
        var principal = new OperatorUser(op, "unused", 0);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(OperatorMfaService.VERIFIED, true);
        return session;
    }

    private Operator createOperator(String hash) {
        String id = id();
        var operator = new Operator(id, id + "@example.test", "Test platform operator");
        update(
                "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                id,
                operator.email(),
                operator.name(),
                hash);
        return operator;
    }

    private ResultActions read(MockHttpSession session, String path) throws Exception {
        return mvc.perform(get(path).session(session));
    }

    /** A public activation call from its own client address (the failure limit is per address). */
    private ResultActions activation(String path, Map<String, String> body) throws Exception {
        var random = java.util.concurrent.ThreadLocalRandom.current();
        String address = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
        return mvc.perform(commandRequest(path, body).with(request -> {
            request.setRemoteAddr(address);
            return request;
        }));
    }

    @SuppressWarnings("unchecked")
    private static String token(Map<String, Object> response) {
        String path = str((Map<String, Object>) response.get("activation"), "path");
        assertThat(path).startsWith("/activate#token=");
        return path.substring("/activate#token=".length());
    }

    private ResultActions loginAttempt(String email, String password) throws Exception {
        return mvc.perform(
                post("/api/auth/login").with(csrf()).param("email", email).param("password", password));
    }

    private Map<String, String> provisionBody(String plan) {
        return Map.of(
                "name",
                "Test manufacturing workspace",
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
    }

    private Map<String, String> newUser() {
        return Map.of("email", id() + "@example.test", "name", "New user", "role", "VIEWER", "password", PASSWORD);
    }

    private void assign(Actor admin, String prefix, List<String> modules, Integer seats, String until)
            throws Exception {
        var session = operatorSession(createOperator("unused"));
        String code = planCode(prefix);
        savePlan(session, code, modules, seats);
        changePlan(
                        session,
                        PREFIX + "/workspaces/" + admin.tenant(),
                        code,
                        Store.today().toString(),
                        until)
                .andExpect(status().isOk());
    }

    private static String planCode(String prefix) {
        return prefix + "_" + id().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
    }

    private void savePlan(MockHttpSession session, String code, List<String> modules, Integer seats) throws Exception {
        var plan = new java.util.LinkedHashMap<String, Object>();
        plan.put("code", code);
        plan.put("name", "Test plan");
        plan.put("modules", modules);
        plan.put("seatLimit", seats);
        plan.put("active", true);
        command(session, PREFIX + "/plans", plan).andExpect(status().isOk());
    }

    private ResultActions changePlan(MockHttpSession session, String workspace, String plan, String from, String until)
            throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("planCode", plan);
        body.put("effectiveFrom", from);
        body.put("trialEndsOn", until);
        body.put("reason", REASON.get("reason"));
        return command(session, workspace + "/change-plan", body);
    }
}
