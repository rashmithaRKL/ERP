package lk.dexlanka.erp.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.jobs.BackgroundJobTestWorker;
import lk.dexlanka.erp.operations.LogContext;
import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.outbox.OutboxTestRelay;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.CompanyContext;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.TenantScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;

/**
 * MB-1g, async paths (MB-1e, {@code docs/security/ASYNC_TENANCY.md}): an outbox message of one workspace is delivered
 * in that workspace's context only, a job of workspace A cannot read or act for workspace B (by SQL, by an actor, by
 * opening a scope), per-workspace loops run each workspace in a clean scope (a failure ends only its own turn), and no
 * scope outlives its work, after an exception too. Runs as the runtime role, so row-level security is real.
 */
class AsyncTenantIsolationTest extends IntegrationTestBase {
    @Autowired
    OutboxDeliveryService deliveries;

    @Autowired
    BackgroundJobQueue jobs;

    /** What a piece of background work saw of its context. */
    record Seen(
            String workspace,
            String context,
            String bound,
            String logged,
            long ownRows,
            long otherRows,
            String crossSql,
            String crossActor,
            String crossScope) {}

    @AfterEach
    void nothingLeaksIntoTheTestThread() {
        assertThat(TenantContext.current()).isNull();
        assertThat(TenantScope.bound()).isNull();
        assertThat(MDC.get(LogContext.TENANT_ID)).isNull();
        assertThat(CompanyContext.current()).isNull();
    }

    @Test
    void anOutboxMessageIsDeliveredInItsOwnWorkspaceOnlyAndCannotReachTheOther() {
        String type = "OUTBOX_TEST_TENANCY";
        var a = createUser(createTenant("Async A").id(), "ADMIN");
        var b = createUser(createTenant("Async B").id(), "ADMIN");
        var seen = new CopyOnWriteArrayList<Seen>();
        var consumer = consumer("TEST_TENANCY", type, event -> {
            String other = event.tenantId().equals(a.tenant()) ? b.tenant() : a.tenant();
            seen.add(observe(event.tenantId(), other, other.equals(a.tenant()) ? a : b));
        });
        OutboxTestRelay.relay(deliveries, consumer);
        // Interleaved, so one worker pass alternates between the two workspaces.
        for (int i = 0; i < 3; i++) {
            s.audit(a, type, "a-" + i, "Synthetic A " + i);
            s.audit(b, type, "b-" + i, "Synthetic B " + i);
        }
        OutboxTestRelay.relay(deliveries, consumer);
        BackgroundJobTestWorker.poll(jobs, consumer);

        assertThat(seen).hasSize(6);
        for (Seen x : seen) {
            assertThat(x.context()).as("row-level security context").isEqualTo(x.workspace());
            assertThat(x.bound()).as("bound workspace").isEqualTo(x.workspace());
            assertThat(x.logged()).as("logging context").isEqualTo(x.workspace());
            assertThat(x.ownRows()).as("own outbox events visible").isEqualTo(3);
            assertThat(x.otherRows()).as("the other workspace's outbox events").isZero();
            assertThat(x.crossSql()).as("SQL update of the other workspace").isEqualTo("0 rows");
            assertThat(x.crossActor())
                    .as("acting as the other workspace's user")
                    .isEqualTo("refused");
            assertThat(x.crossScope()).as("opening the other workspace").isEqualTo("refused");
        }
        assertThat(seen).extracting(Seen::workspace).containsOnly(a.tenant(), b.tenant());
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE action='TENANCY_CROSS_ACTOR'"))
                .isZero();
        assertThat(rows("SELECT name FROM users WHERE id IN (?,?) ORDER BY name", a.id(), b.id()))
                .extracting(r -> r.get("name"))
                .containsExactly("ADMIN", "ADMIN");
    }

    @Test
    void aJobOfOneWorkspaceCannotTouchAnotherEvenWhenItsPayloadNamesIt() {
        var a = createUser(createTenant("Job A").id(), "ADMIN");
        var b = createUser(createTenant("Job B").id(), "ADMIN");
        var seen = new CopyOnWriteArrayList<Seen>();
        var handler = new BackgroundJobHandler() {
            @Override
            public String kind() {
                return "TEST_TENANCY_JOB";
            }

            @Override
            public void run(BackgroundJob job) {
                String target = job.payload().path("workspace").asText();
                seen.add(observe(job.tenantId(), target, b));
            }
        };
        s.audit(b, "TENANCY_B_DATA", "b", "B's own data");
        var payload = JsonNodeFactory.instance.objectNode().put("workspace", b.tenant());
        TenantContext.run(a.tenant(), () -> jobs.enqueue(a.tenant(), handler.kind(), id(), payload, Instant.now(), 1));
        // A forged row: workspace A's job whose payload names B (the fixture role writes it directly).
        update(
                "INSERT INTO background_jobs(id,tenant_id,kind,deduplication_key,payload,next_action_at,max_attempts)"
                        + " VALUES(gen_random_uuid(),?,?,?,CAST(? AS jsonb),now(),1)",
                a.tenant(),
                handler.kind(),
                id(),
                payload.toString());
        BackgroundJobTestWorker.poll(jobs, handler);

        assertThat(seen).hasSize(2).allSatisfy(x -> {
            assertThat(x.workspace()).isEqualTo(a.tenant());
            assertThat(x.context()).isEqualTo(a.tenant());
            assertThat(x.bound()).isEqualTo(a.tenant());
            assertThat(x.otherRows()).isZero();
            assertThat(x.crossSql()).isEqualTo("0 rows");
            assertThat(x.crossActor()).isEqualTo("refused");
            assertThat(x.crossScope()).isEqualTo("refused");
        });
        assertThat(rows("SELECT action FROM audit_events WHERE tenant_id=?", b.tenant()))
                .extracting(r -> r.get("action"))
                .containsExactly("TENANCY_B_DATA");
        assertThat(row("SELECT name FROM users WHERE id=?", b.id())).containsEntry("name", "ADMIN");
        assertThat(count(
                        "SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND kind=? AND status='SUCCEEDED'",
                        a.tenant(),
                        handler.kind()))
                .isEqualTo(2);
    }

    @Test
    void aPerWorkspaceLoopRunsEachInACleanScopeAndAFailureEndsOnlyItsOwnTurn() {
        var a = createTenant("Loop A").id();
        var b = createTenant("Loop B").id();
        var c = createTenant("Loop C").id();
        for (String t : List.of(a, b, c))
            update(
                    "INSERT INTO audit_events(id,tenant_id,actor,action,reference,detail) VALUES(?,?,'test','LOOP','x','x')",
                    id(),
                    t);
        var seen = new ArrayList<Map<String, Object>>();
        List<String> failed = TenantScope.forEachTenant(List.of(a, b, c), "Test loop", tenant -> {
            seen.add(Map.of(
                    "tenant",
                    tenant,
                    "context",
                    TenantContext.current(),
                    "bound",
                    TenantScope.bound(),
                    "logged",
                    MDC.get(LogContext.TENANT_ID),
                    "visible",
                    s.db().queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='LOOP'", Long.class)));
            if (tenant.equals(b)) throw new IllegalStateException("Synthetic failure in one workspace");
        });

        assertThat(failed).containsExactly(b);
        assertThat(seen).hasSize(3);
        for (var x : seen) {
            assertThat(x.get("context")).isEqualTo(x.get("tenant"));
            assertThat(x.get("bound")).isEqualTo(x.get("tenant"));
            assertThat(x.get("logged")).isEqualTo(x.get("tenant"));
            assertThat(x.get("visible")).as("only its own workspace's row").isEqualTo(1L);
        }
    }

    @Test
    void aScopeIsRestoredAfterAnExceptionAndNestsOnlyForTheSameWorkspace() {
        var a = createUser(createTenant("Scope A").id(), "ADMIN");
        var b = createTenant("Scope B").id();

        assertThatThrownBy(() -> TenantScope.run(a.tenant(), "Test", () -> {
                    throw new IllegalStateException("Synthetic");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(TenantContext.current()).isNull();
        assertThat(TenantScope.bound()).isNull();

        String nested = TenantScope.call(a.tenant(), "Outer", () -> TenantScope.call(a, TenantContext::current));
        assertThat(nested).isEqualTo(a.tenant());
        assertThatThrownBy(() -> TenantScope.run(a.tenant(), "Outer", () -> TenantScope.run(b, "Inner", () -> {})))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> TenantScope.run(a.tenant(), "Outer", () -> TenantContext.run(b, () -> {})))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(TenantContext.current()).isNull();

        // The actor's company is the scope's company, and only for the scope; no company means the whole workspace.
        var inCompany = a.inCompany(a.tenant(), "ADMIN");
        assertThat(TenantScope.call(inCompany, CompanyContext::current)).isEqualTo(a.tenant());
        assertThat(TenantScope.call(a, CompanyContext::current)).isNull();
        assertThat(CompanyContext.current()).isNull();
        // Outside any scope (a scheduler thread) work for another workspace is not refused by the binding.
        assertThat(TenantScope.call(b, "Next", TenantContext::current)).isEqualTo(b);
    }

    /**
     * Records the context of background work for {@code workspace} and tries three ways into {@code other}: an SQL
     * update by its id, a service method with one of its users, and an explicit scope.
     */
    private Seen observe(String workspace, String other, Actor otherUser) {
        long own = s.db().queryForObject(
                        "SELECT COUNT(*) FROM outbox_events WHERE tenant_id=? AND event_type='OUTBOX_TEST_TENANCY'",
                        Long.class,
                        workspace);
        long others = s.db().queryForObject("SELECT COUNT(*) FROM outbox_events WHERE tenant_id=?", Long.class, other);
        int updated = s.db().update("UPDATE users SET name='tampered' WHERE tenant_id=?", other);
        String actor;
        try {
            s.audit(otherUser, "TENANCY_CROSS_ACTOR", "x", "must not be written");
            actor = "written";
        } catch (AccessDeniedException e) {
            actor = "refused";
        }
        String scope;
        try {
            TenantContext.run(other, () -> {});
            scope = "opened";
        } catch (AccessDeniedException e) {
            scope = "refused";
        }
        return new Seen(
                workspace,
                TenantContext.current(),
                TenantScope.bound(),
                MDC.get(LogContext.TENANT_ID),
                own,
                others,
                updated + " rows",
                actor,
                scope);
    }

    private OutboxConsumer consumer(String key, String type, Consumer<OutboxEvent> receiver) {
        return new OutboxConsumer(deliveries, key, Set.of(type)) {
            @Override
            protected void receive(OutboxEvent event) {
                receiver.accept(event);
            }
        };
    }
}
