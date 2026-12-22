package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.operations.BuildVersion;
import lk.dexlanka.erp.operations.Readiness;
import lk.dexlanka.erp.operations.RequestMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * MB-14a: the liveness and readiness probes (anonymous, {@code {"status":"UP"}} like {@code /api/health}), the build
 * version (signed-in users; the commit and build time for administrators and platform operators only, nobody in the
 * hosted demo) and the probes' exclusion from the request counters.
 */
class OperationsEndpointsTest extends IntegrationTestBase {
    @Autowired
    BuildVersion build;

    @Autowired
    RequestMetrics metrics;

    @Test
    void livenessAndReadinessAreOpenUncachedAndAnswerUp() throws Exception {
        mvc.perform(get("/api/health/live"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().exists(RequestCorrelation.HEADER));
        var ready = json(mvc.perform(get("/api/health/ready"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store"))));
        assertThat(ready).containsOnlyKeys("status", "checks").containsEntry("status", "UP");
        assertThat(ready.get("checks")).isEqualTo(Map.of("database", "UP", "migrations", "UP", "disk", "UP"));
        // No version, path, size or error in the public answer.
        assertThat(ready.toString()).doesNotContain("migrationExpected").doesNotContain("/");
    }

    @Test
    void theV1HealthAnswerIsUnchangedForExistingMonitors() throws Exception {
        assertThat(json(mvc.perform(get("/api/health")).andExpect(status().isOk())))
                .isEqualTo(Map.of("status", "UP"));
    }

    @Test
    void aReadinessFailureIs503WithOnlyTheFailedCheckNamed() throws Exception {
        var failing = mock(Readiness.class);
        var checks = new LinkedHashMap<String, String>();
        checks.put("database", "DOWN");
        checks.put("migrations", "DOWN");
        checks.put("disk", "UP");
        when(failing.check()).thenReturn(new Readiness.Report(false, checks, false));
        var standalone = MockMvcBuilders.standaloneSetup(new OperationsController(failing, build, false))
                .build();
        standalone
                .perform(get("/api/health/ready"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.checks.database").value("DOWN"))
                .andExpect(jsonPath("$.checks.disk").value("UP"));
        // Liveness never asks the database (nor the readiness checks).
        standalone.perform(get("/api/health/live")).andExpect(status().isOk());
        verify(failing, times(1)).check();
    }

    @Test
    void theCommitAndBuildTimeAreForAdministratorsAndOperatorsOtherUsersGetTheVersionOnly() throws Exception {
        mvc.perform(get("/api/version")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(build.version()))
                .andExpect(jsonPath("$.commit").doesNotExist());

        String tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        var body = json(mvc.perform(get("/api/version").with(as(admin))).andExpect(status().isOk()));
        assertThat(body).containsOnlyKeys("version", "commit", "buildTime");
        assertThat(body).containsEntry("version", build.version()).containsEntry("commit", build.commit());
        assertThat(build.version()).isNotBlank();
        assertThat(build.commit()).matches("unknown|[0-9a-f]{7,12}");

        for (String role : new String[] {"OPERATOR", "PLANNER", "WAREHOUSE"}) {
            var user = createUser(tenant, role);
            assertThat(json(mvc.perform(get("/api/version").with(as(user))).andExpect(status().isOk())))
                    .as(role)
                    .containsOnlyKeys("version")
                    .containsEntry("version", build.version());
        }

        var operator = json(mvc.perform(get("/api/version").session(operatorSession(createOperator())))
                .andExpect(status().isOk()));
        assertThat(operator).containsOnlyKeys("version", "commit", "buildTime");
        mvc.perform(get("/api/health/ready").session(operatorSession(createOperator())))
                .andExpect(status().isOk());
    }

    @Test
    void inTheHostedDemoNobodyGetsTheCommitBecauseAnyVisitorCanBeTheAdministrator() throws Exception {
        var demo = MockMvcBuilders.standaloneSetup(new OperationsController(mock(Readiness.class), build, true))
                .build();
        var admin = new ErpUser(new Actor(id(), createTenant().id(), "admin@example.test", "Admin", "ADMIN"), "unused");
        demo.perform(get("/api/version")
                        .principal(
                                UsernamePasswordAuthenticationToken.authenticated(admin, null, admin.getAuthorities())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(build.version()))
                .andExpect(jsonPath("$.commit").doesNotExist())
                .andExpect(jsonPath("$.buildTime").doesNotExist());
    }

    @Test
    @SuppressWarnings("unchecked")
    void healthProbesAreNotCountedAndOtherRequestsAreCountedByWorkspace() throws Exception {
        var tenant = createTenant().id();
        var user = createUser(tenant, "ADMIN");
        long before = requests((Map<String, Object>) metrics.snapshot().get("all"));
        for (String probe : List.of("/api/health", "/api/health/live", "/api/health/ready"))
            mvc.perform(get(probe).with(as(user))).andExpect(status().isOk());
        assertThat(requests((Map<String, Object>) metrics.snapshot().get("all")))
                .isEqualTo(before);

        mvc.perform(get("/api/version").with(as(user))).andExpect(status().isOk());
        mvc.perform(get("/api/unknown-mb14a-route").with(as(user))).andExpect(status().isNotFound());
        var snapshot = metrics.snapshot();
        assertThat(requests((Map<String, Object>) snapshot.get("all"))).isEqualTo(before + 2);
        var row = ((List<Map<String, Object>>) snapshot.get("workspaces"))
                .stream()
                        .filter(w -> tenant.equals(w.get("workspaceId")))
                        .findFirst()
                        .orElseThrow();
        assertThat(row).containsEntry("requests", 2L).containsEntry("clientErrors", 1L);
    }

    private static long requests(Map<String, Object> counters) {
        return ((Number) counters.get("requests")).longValue();
    }

    private Operator createOperator() {
        String id = id();
        var operator = new Operator(id, id + "@example.test", "Test platform operator");
        update(
                "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,'unused')",
                id,
                operator.email(),
                operator.name());
        return operator;
    }

    /** A verified (two-step completed) operator session, like ProvisioningIntegrationTest's. */
    static MockHttpSession operatorSession(Operator op) {
        var principal = new OperatorUser(op, "unused", 0);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(OperatorMfaService.VERIFIED, true);
        return session;
    }
}
