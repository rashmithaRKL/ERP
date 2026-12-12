package lk.dexlanka.erp.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.jobs.BackgroundJobTestWorker;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxDeliveryTest extends IntegrationTestBase {
    @Autowired
    OutboxDeliveryService deliveries;

    @Autowired
    BackgroundJobQueue jobs;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void capturesOnlyNewMatchingEventsAndDeliversToEachSubscriber() {
        String type = "OUTBOX_TEST_FANOUT";
        var first = createUser(createTenant().id(), "ADMIN");
        var second = createUser(createTenant().id(), "PLANNER");
        publish(first, type, "old");
        var receivedA = new ArrayList<OutboxEvent>();
        var receivedB = new ArrayList<OutboxEvent>();
        var consumerA = consumer("TEST_FANOUT_A", type, receivedA::add);
        var consumerB = consumer("TEST_FANOUT_B", type, receivedB::add);
        var relay = new OutboxRelay(deliveries, List.of(consumerA, consumerB));
        relay.poll();

        publish(first, type, "first");
        publish(second, type, "second");
        publish(first, "OUTBOX_TEST_UNSUBSCRIBED", "unsubscribed");
        assertThat(count(
                        "SELECT COUNT(*) FROM outbox_deliveries WHERE consumer_key=? AND job_id IS NULL",
                        consumerA.key()))
                .isEqualTo(2);

        relay.poll();
        BackgroundJobTestWorker.poll(jobs, consumerA, consumerB);
        relay.poll();
        BackgroundJobTestWorker.poll(jobs, consumerA, consumerB);

        assertThat(receivedA)
                .extracting(event -> List.of(
                        event.tenantId(),
                        event.reference(),
                        event.payload().path("detail").asText()))
                .containsExactlyInAnyOrder(
                        List.of(first.tenant(), "first", "Synthetic first"),
                        List.of(second.tenant(), "second", "Synthetic second"));
        assertThat(receivedB).containsExactlyInAnyOrderElementsOf(receivedA);
        assertThat(delivered(consumerA.key())).isEqualTo(2);
        assertThat(delivered(consumerB.key())).isEqualTo(2);
    }

    @Test
    void producerRollbacksAlsoRemoveTheDeliveryAndTheAuditEvent() {
        String type = "OUTBOX_TEST_ROLLBACK";
        var actor = createUser(createTenant().id(), "ADMIN");
        var consumer = consumer("TEST_ROLLBACK", type, ignored -> {});
        deliveries.relay(consumer);

        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    publish(actor, type, "rolled-back");
                    throw new IllegalStateException("Synthetic producer rollback");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action=?", actor.tenant(), type))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM outbox_events WHERE tenant_id=? AND event_type=?", actor.tenant(), type))
                .isZero();
        assertThat(deliveries.relay(consumer)).isZero();
        assertThat(count("SELECT COUNT(*) FROM outbox_deliveries WHERE consumer_key=?", consumer.key()))
                .isZero();
    }

    @Test
    void longBacklogsAreSplitIntoBatchesAcrossConcurrentRelays() throws Exception {
        String type = "OUTBOX_TEST_CONCURRENT";
        var actor = createUser(createTenant().id(), "ADMIN");
        var consumer = consumer("TEST_CONCURRENT", type, ignored -> {});
        deliveries.relay(consumer);
        update("""
                INSERT INTO outbox_events(id,tenant_id,event_type,reference,payload)
                SELECT ? || '-' || seq, ?, ?, seq::text, '{}'::jsonb FROM generate_series(1, 80) AS seq
                """, id(), actor.tenant(), type);

        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Relay did not start");
                return deliveries.relay(consumer);
            });
            var second = executor.submit(() -> {
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Relay did not start");
                return deliveries.relay(consumer);
            });
            start.countDown();
            int firstBatch = first.get(10, TimeUnit.SECONDS);
            int secondBatch = second.get(10, TimeUnit.SECONDS);
            assertThat(firstBatch + secondBatch).isEqualTo(80);
            assertThat(firstBatch).isBetween(30, 50);
            assertThat(secondBatch).isBetween(30, 50);
        }
        assertThat(count(
                        "SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND kind=?",
                        actor.tenant(),
                        consumer.kind()))
                .isEqualTo(80);
        assertThat(count("SELECT COUNT(DISTINCT job_id) FROM outbox_deliveries WHERE consumer_key=?", consumer.key()))
                .isEqualTo(80);
        assertThat(deliveries.relay(consumer)).isZero();
    }

    @Test
    void retriesAFailedConsumerIndependentlyAndDeadLettersItsDelivery() {
        String type = "OUTBOX_TEST_RETRY";
        var tenant = createTenant("Original workspace name");
        var actor = createUser(tenant.id(), "ADMIN");
        var failing = consumer("TEST_RETRY_FAILURE", type, event -> {
            update("UPDATE tenants SET name='Rolled back delivery' WHERE id=?", event.tenantId());
            throw new IllegalStateException("Synthetic delivery failure");
        });
        var other = new ArrayList<OutboxEvent>();
        var healthy = consumer("TEST_RETRY_OTHER", type, other::add);
        var relay = new OutboxRelay(deliveries, List.of(failing, healthy));
        relay.poll();
        publish(actor, type, "retry");
        relay.poll();
        var failedJob = jobId(failing.key());

        BackgroundJobTestWorker.poll(jobs, failing, healthy);
        assertThat(jobStatus(failedJob)).isEqualTo("QUEUED");
        assertThat(delivered(failing.key())).isZero();
        assertThat(delivered(healthy.key())).isEqualTo(1);
        assertThat(other).hasSize(1);

        for (int attempt = 2; attempt <= 5; attempt++) {
            update("UPDATE background_jobs SET next_action_at=now() - interval '1 minute' WHERE id=?", failedJob);
            relay.poll();
            BackgroundJobTestWorker.poll(jobs, failing, healthy);
        }

        assertThat(jobStatus(failedJob)).isEqualTo("DEAD");
        assertThat(count("SELECT COUNT(*) FROM background_job_runs WHERE job_id=? AND outcome='FAILED'", failedJob))
                .isEqualTo(5);
        assertThat(delivered(failing.key())).isZero();
        assertThat(other).hasSize(1);
        assertThat(row("SELECT name FROM tenants WHERE id=?", tenant.id()))
                .containsEntry("name", "Original workspace name");
    }

    @Test
    void rejectsAnIncorrectWorkspaceAndSkipsAnAlreadyDeliveredJob() {
        String type = "OUTBOX_TEST_RECEIPT";
        var actor = createUser(createTenant().id(), "ADMIN");
        var another = createTenant().id();
        var seen = new ArrayList<OutboxEvent>();
        var consumer = consumer("TEST_RECEIPT", type, seen::add);
        deliveries.relay(consumer);
        publish(actor, type, "receipt");
        deliveries.relay(consumer);
        UUID job = jobId(consumer.key());
        var payload = JsonNodeFactory.instance.objectNode();
        var tx = new TransactionTemplate(transactions);

        assertThatThrownBy(() -> tx.executeWithoutResult(
                        status -> consumer.run(new BackgroundJob(job, another, consumer.kind(), payload, 1))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("job and workspace");
        assertThat(seen).isEmpty();

        BackgroundJobTestWorker.poll(jobs, consumer);
        tx.executeWithoutResult(
                status -> consumer.run(new BackgroundJob(job, actor.tenant(), consumer.kind(), payload, 2)));

        assertThat(seen).hasSize(1);
        assertThat(delivered(consumer.key())).isEqualTo(1);
        assertThat(jobStatus(job)).isEqualTo("SUCCEEDED");
    }

    @Test
    void keepsSubscriptionsStableAcrossWorkerVersions() {
        var actor = createUser(createTenant().id(), "ADMIN");
        String kind = "TEST_STABLE_SUBSCRIPTION";
        String type = "OUTBOX_TEST_STABLE";
        var seen = new ArrayList<OutboxEvent>();
        var original = consumer(kind, type, seen::add);
        var changed = consumer(kind, "OUTBOX_TEST_CHANGED", ignored -> {});
        deliveries.relay(original);

        assertThatThrownBy(() -> deliveries.relay(changed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("subscriptions changed");
        publish(actor, type, "original");
        publish(actor, "OUTBOX_TEST_CHANGED", "changed");
        assertThat(deliveries.relay(original)).isEqualTo(1);
        BackgroundJobTestWorker.poll(jobs, original);

        assertThat(seen).singleElement().extracting(OutboxEvent::reference).isEqualTo("original");
    }

    private OutboxConsumer consumer(String key, String type, Consumer<OutboxEvent> receiver) {
        return new OutboxConsumer(deliveries, key, Set.of(type)) {
            @Override
            protected void receive(OutboxEvent event) {
                receiver.accept(event);
            }
        };
    }

    private void publish(Actor actor, String type, String reference) {
        s.audit(actor, type, reference, "Synthetic " + reference);
    }

    private long delivered(String consumer) {
        return count(
                "SELECT COUNT(*) FROM outbox_deliveries WHERE consumer_key=? AND delivered_at IS NOT NULL", consumer);
    }

    private UUID jobId(String consumer) {
        return (UUID) row("SELECT job_id FROM outbox_deliveries WHERE consumer_key=?", consumer)
                .get("job_id");
    }

    private String jobStatus(UUID job) {
        return str(row("SELECT status FROM background_jobs WHERE id=?", job), "status");
    }
}
