package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.ErpUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Read-only mode: business writes are refused with 403 {@code LICENCE_READ_ONLY}; reads, exports, sign-in/out,
 * password routes, licence upload and user deactivation keep working; nothing is deleted or hidden.
 */
class ReadOnlyEnforcementTest extends LicensingTestSupport {
    @Autowired
    ObjectMapper json;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anExpiredLicenceBlocksBusinessWritesButNeverReadsOrRecoveryRoutes() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var planner = createUser(t.id(), "PLANNER", "planner-password-123456");
        var leaver = createUser(t.id(), "OPERATOR");
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'RM-RO','Resin','RAW_MATERIAL','kg',10,0)",
                id(),
                t.id());
        long items = count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t.id());
        long audit = count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=?", t.id());
        expiredLicence(t, 20);
        assertThat(state(t)).isEqualTo("EXPIRED");

        // Business writes: refused before the controller runs (even an invalid body gets the licence answer).
        command(planner, "/api/items", Map.of())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"))
                .andExpect(jsonPath("$.state").value("EXPIRED"))
                .andExpect(jsonPath("$.message")
                        .value(org.hamcrest.Matchers.containsString(
                                "Your data is safe and can still be viewed and exported")));
        command(admin, "/api/users", Map.of()).andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
        postAs(admin, "/api/admin/users/" + leaver.id() + "/reactivate")
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
        command(admin, "/api/admin/imports/items/validate", Map.of("fileName", "a.csv", "content", "sku"))
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));

        // Reads, reports and exports always work, and show every record.
        query(planner, "/api/state?days=7").andExpect(status().isOk());
        assertThat(json(query(planner, "/api/items?limit=50").andExpect(status().isOk()))
                        .get("items"))
                .asList()
                .hasSize((int) items);
        query(admin, "/api/admin/audit/export").andExpect(status().isOk());
        query(admin, "/api/reports/costs").andExpect(status().isOk());
        query(admin, "/api/licence")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readOnly").value(true));
        var state =
                (Map<String, Object>) json(query(planner, "/api/state?days=7")).get("licence");
        assertThat(state).containsEntry("readOnly", true).containsEntry("state", "EXPIRED");

        // Sign-in, password and sign-out are never blocked.
        var session = login(planner.email(), "planner-password-123456");
        mvc.perform(
                        post("/api/auth/password")
                                .with(csrf())
                                .session(session)
                                .contentType("application/json")
                                .header("Idempotency-Key", id())
                                .content(
                                        "{\"currentPassword\":\"wrong-password-000000\",\"newPassword\":\"another-password-123456\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/auth/logout").with(csrf()).session(session)).andExpect(status().isNoContent());

        // Administrators can still reset passwords and deactivate users (brings counts within limits).
        postAs(admin, "/api/admin/users/" + planner.id() + "/reset-password").andExpect(status().isOk());
        postAs(admin, "/api/admin/users/" + leaver.id() + "/deactivate").andExpect(status().isOk());

        // Nothing was deleted or hidden.
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t.id()))
                .isEqualTo(items);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=?", t.id()))
                .isGreaterThan(audit);

        // Installing a renewed licence is allowed and ends read-only mode.
        upload(admin, signed(payload(t, 365, 10))).andExpect(status().isOk());
        command(admin, "/api/items", Map.of()).andExpect(status().isBadRequest()); // reaches validation again
    }

    @Test
    void graceAndEvaluationAllowWritesMissingAndInvalidAfterEvaluationDoNot() throws Exception {
        var grace = createTenant();
        var graceUser = createUser(grace.id(), "PLANNER");
        expiredLicence(grace, 3);
        assertThat(state(grace)).isEqualTo("GRACE");
        command(graceUser, "/api/items", Map.of()).andExpect(status().isBadRequest());
        var graceState = (Map<String, Object>)
                json(query(graceUser, "/api/state?days=7")).get("licence");
        assertThat(graceState).containsEntry("readOnly", false).containsEntry("graceDaysLeft", 10);
        assertThat(graceState.get("message").toString()).contains("grace period", "Your data is safe");

        var fresh = createTenant();
        var freshUser = createUser(fresh.id(), "PLANNER");
        assertThat(state(fresh)).isEqualTo("EVALUATION");
        command(freshUser, "/api/items", Map.of()).andExpect(status().isBadRequest());

        endEvaluation(fresh);
        assertThat(state(fresh)).isEqualTo("MISSING");
        command(freshUser, "/api/items", Map.of())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.state").value("MISSING"))
                .andExpect(
                        jsonPath("$.message").value(org.hamcrest.Matchers.containsString("no licence is installed")));

        var invalid = createTenant();
        var invalidUser = createUser(invalid.id(), "PLANNER");
        String wrongInstallation = signed(payload(invalid, 365, 5).put("installationId", "elsewhere"));
        installRaw(
                invalid,
                wrongInstallation,
                java.time.Instant.now(),
                java.time.Instant.now().plusSeconds(86_400));
        assertThat(state(invalid)).isEqualTo("EVALUATION");
        endEvaluation(invalid);
        assertThat(state(invalid)).isEqualTo("INVALID");
        command(invalidUser, "/api/items", Map.of())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.state").value("INVALID"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void twoStepSignInAndFinanceReadsAndExportsKeepWorkingInReadOnlyMode() throws Exception {
        var t = createTenant();
        String password = "read-only-password-123456";
        var admin = createUser(t.id(), "ADMIN", password);
        var planner = createUser(t.id(), "PLANNER", password);
        expiredLicence(t, 30);
        assertThat(state(t)).isEqualTo("EXPIRED");

        // V17 two-step sign-in: set-up, enabling, the code step of a sign-in and an administrator's reset.
        var session = login(planner.email(), password);
        String secret =
                str(json(command(session, "/api/auth/mfa/setup", Map.of()).andExpect(status().isOk())), "secret");
        var enabled = json(command(
                        session,
                        "/api/auth/mfa/enable",
                        Map.of("currentPassword", password, "code", lk.dexlanka.erp.platform.TotpCodes.now(secret)))
                .andExpect(status().isOk()));
        String recovery = ((List<String>) enabled.get("recoveryCodes")).getFirst();
        var pending = login(planner.email(), password);
        command(pending, "/api/auth/mfa/verify", Map.of("code", recovery))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));
        command(pending, "/api/auth/mfa/recovery-codes", Map.of("currentPassword", password, "code", "000000"))
                .andExpect(notBlocked()); // a wrong code, not the licence, decides the answer
        command(admin, "/api/admin/users/" + planner.id() + "/reset-mfa", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfa_enabled").value(false));

        // Phase 4/5 reads and exports (GET) and the tax calculation that stores nothing.
        for (String read : List.of(
                "/api/accounting/accounts",
                "/api/accounting/trial-balance",
                "/api/accounting/statements/profit-and-loss/export",
                "/api/accounting/statements/balance-sheet/export",
                "/api/accounting/statements/cash-book/export",
                "/api/tax/register/export",
                "/api/payables/ageing",
                "/api/analytics/operations")) query(admin, read).andExpect(status().isOk());
        command(admin, "/api/tax/calculate", Map.of("direction", "OUTPUT", "date", "2026-12-01", "lines", List.of()))
                .andExpect(notBlocked());

        // Their business writes are refused.
        command(admin, "/api/accounting/journals", Map.of())
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
        command(admin, "/api/payables/payments", Map.of())
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
        command(admin, "/api/receivables/invoices", Map.of())
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
    }

    /** The licence did not refuse the request (it may still fail its own validation). */
    static org.springframework.test.web.servlet.ResultMatcher notBlocked() {
        return result -> assertThat(result.getResponse().getContentAsString()).doesNotContain(LicenceEnforcement.CODE);
    }

    @Test
    void theAllowListCoversRecoveryExportAndFutureMfaAndBackupRoutes() {
        var policy = new ReadOnlyPolicy(List.of("/api/custom/**"));
        for (String allowed : List.of(
                "/api/auth/password",
                "/api/auth/mfa/verify",
                "/api/auth/mfa/setup",
                "/api/auth/mfa/enable",
                "/api/auth/mfa/recovery-codes",
                "/api/auth/mfa/disable",
                "/api/tax/calculate",
                "/api/accounting/statements/profit-and-loss/export",
                "/api/payables/payment-runs/{id}/export",
                "/api/auth/demo",
                "/api/licence",
                "/api/licence/online-check",
                "/api/admin/users/{id}/deactivate",
                "/api/admin/users/{id}/reset-password",
                "/api/admin/users/{id}/mfa/reset",
                "/api/admin/users/{id}/reset-mfa",
                "/api/admin/backups",
                "/api/admin/backups/run",
                "/api/backup/now",
                "/api/recalls/{id}/notifications/export",
                "/api/custom/thing"))
            assertThat(policy.allowed("POST", allowed, false)).as(allowed).isTrue();
        for (String blocked : List.of(
                "/api/items",
                "/api/users",
                "/api/admin/users/{id}",
                "/api/admin/users/{id}/reactivate",
                "/api/admin/imports/{kind}/commit",
                "/api/manufacturing/{id}/actions/{action}",
                "/api/licences",
                "/api/exporter",
                "/api/accounting/journals",
                "/api/receivables/invoices/preview",
                "/api/telemetry/import",
                "/api/tax/codes"))
            assertThat(policy.allowed("POST", blocked, false)).as(blocked).isFalse();
        assertThat(policy.allowed("GET", "/api/items", false)).isTrue();
        assertThat(policy.allowed("HEAD", "/api/items", false)).isTrue();
        assertThat(policy.allowed("DELETE", "/api/items", false)).isFalse();
        assertThat(policy.allowed("POST", "/api/items", true)).isTrue(); // @ReadOnlyAllowed
    }

    @Test
    void theDemoSettingNeverBlocksAndReportsADemoState() throws Exception {
        var t = createTenant();
        var planner = createUser(t.id(), "PLANNER");
        endEvaluation(t);
        var demo = with(settings.withEnforce(false));
        assertThat(demo.status(t.id()).state().name()).isEqualTo("DEMO");
        assertThat(demo.readOnly(t.id())).isFalse();
        assertThat(demo.message(demo.status(t.id()))).contains("not enforced");
        expiredLicence(t, 60);
        assertThat(demo.status(t.id()).state().name()).isEqualTo("EXPIRED");
        assertThat(demo.readOnly(t.id())).isFalse();
        // The secure (shared) service blocks the same tenant; an interceptor built on the demo setting does not.
        assertThat(licences.readOnly(t.id())).isTrue();
        assertThat(preHandle(new LicenceEnforcement(demo, settings.withEnforce(false), json), planner))
                .isTrue();
        assertThat(preHandle(new LicenceEnforcement(licences, settings, json), planner))
                .isFalse();
    }

    private boolean preHandle(LicenceEnforcement enforcement, Actor actor) throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/items");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/items");
        var user = new ErpUser(actor, "unused");
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()));
        var response = new MockHttpServletResponse();
        boolean allowed = enforcement.preHandle(
                request, response, new HandlerMethod(new Object(), Object.class.getMethod("toString")));
        if (!allowed) assertThat(response.getContentAsString()).contains("LICENCE_READ_ONLY");
        return allowed;
    }

    @Test
    void theNormalProfileIsSecureAndTheDemoProfileRelaxed() {
        var normal = yaml("application.yml");
        assertThat(normal.getProperty("app.licensing.enforce")).isEqualTo("true");
        assertThat(normal.getProperty("app.licensing.trust-dev-keys")).isEqualTo("false");
        var demo = yaml("application-demo.yml");
        assertThat(demo.getProperty("app.licensing.enforce")).isEqualTo("false");
        assertThat(demo.getProperty("app.licensing.trust-dev-keys")).isEqualTo("true");
        // The test context runs the secure defaults.
        assertThat(settings.enforce()).isTrue();
        assertThat(settings.trustDevKeys()).isFalse();
        assertThat(keys.trustsDevelopmentKeys()).isFalse();
    }

    private static java.util.Properties yaml(String name) {
        var factory = new YamlPropertiesFactoryBean();
        factory.setResources(new ClassPathResource(name));
        return factory.getObject();
    }
}
