package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Security hardening review, 22 December 2026 (L5): Ask ERP's in-memory report store is shared fairly between users and
 * workspaces, and each user may ask a bounded number of questions per minute.
 */
class AssistantLimitsTest extends IntegrationTestBase {
    @Autowired
    AskRateLimit asks;

    private static int sequence;

    private static Report report(Instant generatedAt) {
        return new Report(
                "r" + (++sequence),
                ReportKind.SALES,
                "Sales report",
                ReportPeriod.parse("last month", LocalDate.of(2026, 12, 22)),
                false,
                "Fictional Co",
                "LKR",
                generatedAt,
                "Tester",
                List.of(),
                List.of(),
                null,
                null,
                List.of(),
                List.of(),
                List.of());
    }

    private static Actor actor(String tenant, String user) {
        return new Actor(user, tenant, user + "@example.test", user, "ADMIN");
    }

    @Test
    void oneUserCannotPushOtherUsersOrWorkspacesReportsOut() {
        var store = new ReportStore();
        var now = Instant.now();
        var colleague = actor("t1", "colleague");
        var neighbour = actor("t2", "neighbour");
        var kept = report(now.minusSeconds(600));
        var neighbours = report(now.minusSeconds(600));
        store.put(colleague, kept);
        store.put(neighbour, neighbours);

        var flooder = actor("t1", "flooder");
        Report first = null;
        for (int i = 0; i < ReportStore.CAPACITY + 50; i++) {
            var r = report(now.minusSeconds(500).plusMillis(i));
            if (first == null) first = r;
            store.put(flooder, r);
        }
        assertThat(store.get(colleague, kept.id())).contains(kept);
        assertThat(store.get(neighbour, neighbours.id())).contains(neighbours);
        assertThat(store.get(flooder, first.id())).isEmpty();

        // A workspace's users together keep at most PER_TENANT reports; the oldest go first.
        var big = new ReportStore();
        Report oldest = null;
        for (int u = 0; u < ReportStore.PER_TENANT / ReportStore.PER_USER + 1; u++)
            for (int i = 0; i < ReportStore.PER_USER; i++) {
                var r = report(now.minusSeconds(3000).plusSeconds(u * 100L + i));
                if (oldest == null) oldest = r;
                big.put(actor("t3", "u" + u), r);
            }
        assertThat(big.get(actor("t3", "u0"), oldest.id())).isEmpty();
    }

    @Test
    void whenTheStoreIsFullTheLargestWorkspaceGivesWay() {
        var store = new ReportStore();
        var now = Instant.now();
        int tenants = ReportStore.CAPACITY / ReportStore.PER_TENANT;
        Report smallOld = report(now.minusSeconds(3000));
        store.put(actor("small", "u"), smallOld);
        for (int t = 0; t < tenants; t++)
            for (int u = 0; u < ReportStore.PER_TENANT / ReportStore.PER_USER; u++)
                for (int i = 0; i < ReportStore.PER_USER; i++)
                    store.put(
                            actor("big" + t, "u" + u),
                            report(now.minusSeconds(2000).plusMillis(t * 1000L + u * 50L + i)));
        // The small workspace's report is older than all the others but is not the largest workspace's.
        assertThat(store.get(actor("small", "u"), smallOld.id())).contains(smallOld);
    }

    @Test
    void eachUserAsksAtMostTheLimitPerMinute() {
        var limit = new AskRateLimit(3);
        var clock = new AtomicLong(1_000_000);
        limit.clock(clock::get);
        var user = actor("t1", "asker");
        for (int i = 0; i < 3; i++) limit.admit(user);
        assertThatThrownBy(() -> limit.admit(user)).isInstanceOfSatisfying(AskRateLimit.TooManyAsks.class, e -> {
            assertThat(e.getStatusCode().value()).isEqualTo(429);
            assertThat(e.getHeaders().getFirst("Retry-After")).isEqualTo("60");
        });
        limit.admit(actor("t1", "someone-else"));
        clock.addAndGet(60_001);
        limit.admit(user);
        assertThat(limit.users()).isEqualTo(2);
    }

    @Test
    void theAskRouteAnswers429OverTheLimit() throws Exception {
        var admin = createUser(createTenant("Ask limit").id(), "ADMIN");
        while (asks.admit(admin.tenant() + "/" + admin.id()) == 0) {
            // fill this user's minute
        }
        mvc.perform(post("/api/assistant/ask")
                        .with(as(admin))
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"question\":\"Where do I check stock?\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }
}
