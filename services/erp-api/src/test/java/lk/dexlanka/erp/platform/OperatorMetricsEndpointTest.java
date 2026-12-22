package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/**
 * MB-14a: {@code GET /api/operator/metrics}, the in-memory operations metrics, for verified platform operators only.
 * Workspaces appear by id with counters, never by name; each view is a platform audit entry.
 */
class OperatorMetricsEndpointTest extends IntegrationTestBase {
    private static final String PATH = "/api/operator/metrics";

    @Test
    @SuppressWarnings("unchecked")
    void anOperatorSeesRequestsPoolJobsOutboxDiskAndBuildAndTheViewIsAudited() throws Exception {
        String name = "MB14a metrics workspace " + id();
        var tenant = createTenant(name).id();
        var user = createUser(tenant, "ADMIN");
        mvc.perform(get("/api/version").with(as(user))).andExpect(status().isOk());

        var op = createOperator();
        var result = mvc.perform(get(PATH).session(operatorSession(op)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        String raw = result.andReturn().getResponse().getContentAsString();
        var body = json(result);
        assertThat(body)
                .containsKeys(
                        "generatedAt",
                        "build",
                        "requests",
                        "rateLimit",
                        "connectionPool",
                        "readiness",
                        "jobs",
                        "outbox",
                        "jvm");
        assertThat(body).containsEntry("inMemoryCountersResetOnRestart", true);
        assertThat((Map<String, Object>) body.get("build")).containsKeys("version", "commit", "buildTime");
        assertThat((Map<String, Object>) body.get("jobs")).containsKeys("queued", "due", "running", "dead");
        assertThat((Map<String, Object>) body.get("outbox")).containsKeys("unrelayed", "undelivered");
        assertThat((Map<String, Object>) body.get("connectionPool")).containsKey("pooled");
        assertThat((Map<String, Object>) body.get("rateLimit"))
                .containsKeys("enabled", "requestsPerMinute", "burst", "refusedSinceStart");
        var readiness = (Map<String, Object>) body.get("readiness");
        assertThat(readiness).containsEntry("databaseReachable", true).containsKey("migrationApplied");
        assertThat((List<Map<String, Object>>) readiness.get("disks"))
                .isNotEmpty()
                .allSatisfy(disk -> assertThat(disk).containsKeys("freeMb", "minFreeMb", "ok"));

        var requests = (Map<String, Object>) body.get("requests");
        assertThat((List<String>) requests.get("latencyBucketsMillis")).hasSize(9);
        assertThat((List<Map<String, Object>>) requests.get("workspaces"))
                .anySatisfy(w -> assertThat(w).containsEntry("workspaceId", tenant));
        assertThat(raw).doesNotContain(name).doesNotContain(user.email());

        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE operator_id=? AND action='OPERATIONS_METRICS_VIEWED'",
                        op.id()))
                .isEqualTo(1);
    }

    @Test
    void workspaceUsersAndSignedOutClientsAreRefused() throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN");
        mvc.perform(get(PATH).with(as(admin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("OPERATOR_ONLY"));
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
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
    private static MockHttpSession operatorSession(Operator op) {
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
