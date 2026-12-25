package lk.dexlanka.erp.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.Map;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.TenantScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Links each captured event to one durable job for one consumer and records successful delivery. */
@Service
public class OutboxDeliveryService {
    private static final int RELAY_BATCH_SIZE = 50;
    private static final int MAX_ATTEMPTS = 5;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final BackgroundJobQueue jobs;
    private final TransactionTemplate tx;

    OutboxDeliveryService(
            JdbcTemplate db, ObjectMapper json, BackgroundJobQueue jobs, PlatformTransactionManager transactions) {
        this.db = db;
        this.json = json;
        this.jobs = jobs;
        this.tx = new TransactionTemplate(transactions);
    }

    private record Pending(String eventId, String tenantId, OffsetDateTime capturedAt) {}

    private record Delivery(OutboxEvent event, boolean delivered) {}

    /**
     * Registers the consumer, then enqueues a bounded batch. MB-1c: the workspaces with deliveries waiting come from
     * V120's {@code platform_outbox_workspaces} (the oldest first); each workspace's part of the batch is one transaction
     * under its row-level security context (MB-1e: a {@link TenantScope}).
     */
    int relay(OutboxConsumer consumer) {
        register(consumer);
        int relayed = 0;
        for (String workspace : db.queryForList(
                "SELECT * FROM platform_outbox_workspaces(?, ?)", String.class, consumer.key(), RELAY_BATCH_SIZE)) {
            int limit = RELAY_BATCH_SIZE - relayed;
            if (limit <= 0) break;
            Integer batch = TenantScope.call(
                    workspace, "OUTBOX " + consumer.key(), () -> tx.execute(status -> relayIn(consumer, limit)));
            relayed += batch == null ? 0 : batch;
        }
        return relayed;
    }

    private void register(OutboxConsumer consumer) {
        String types = encodedTypes(consumer);
        db.update(
                "INSERT INTO outbox_consumers(consumer_key,event_types) VALUES(?,CAST(? AS jsonb)) ON CONFLICT DO NOTHING",
                consumer.key(),
                types);
        if (!Boolean.TRUE.equals(db.queryForObject(
                "SELECT event_types=CAST(? AS jsonb) FROM outbox_consumers WHERE consumer_key=?",
                Boolean.class,
                types,
                consumer.key()))) throw new IllegalStateException("Outbox subscriptions changed for " + consumer.key());
    }

    private int relayIn(OutboxConsumer consumer, int limit) {
        var pending = db.query(
                """
                SELECT d.event_id, e.tenant_id, d.captured_at
                FROM outbox_deliveries d JOIN outbox_events e ON e.id=d.event_id
                WHERE d.consumer_key=? AND d.job_id IS NULL
                ORDER BY d.captured_at, d.event_id LIMIT ? FOR UPDATE OF d SKIP LOCKED
                """,
                (rs, row) -> new Pending(
                        rs.getString("event_id"),
                        rs.getString("tenant_id"),
                        rs.getObject("captured_at", OffsetDateTime.class)),
                consumer.key(),
                limit);
        for (Pending delivery : pending) {
            var job = jobs.enqueue(
                    delivery.tenantId(),
                    consumer.kind(),
                    delivery.eventId(),
                    json.createObjectNode().put("eventId", delivery.eventId()),
                    delivery.capturedAt().toInstant(),
                    MAX_ATTEMPTS);
            db.update(
                    "UPDATE outbox_deliveries SET job_id=? WHERE consumer_key=? AND event_id=?",
                    job,
                    consumer.key(),
                    delivery.eventId());
        }
        return pending.size();
    }

    /**
     * A replay sees the receipt. Local effects, receipt and job success commit together. MB-1c: under the job's
     * workspace context (the queue already runs the job in it), so a job naming another workspace finds no delivery.
     * MB-1e: the consumer runs bound to the event's workspace ({@link TenantScope}).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void deliver(OutboxConsumer consumer, BackgroundJob job) {
        TenantScope.run(job.tenantId(), "OUTBOX " + consumer.key(), () -> deliverIn(consumer, job));
    }

    private void deliverIn(OutboxConsumer consumer, BackgroundJob job) {
        if (!consumer.kind().equals(job.kind())) throw new IllegalStateException("Outbox job has a different consumer");
        var rows = db.query(
                """
                SELECT e.id,e.tenant_id,e.event_type,e.reference,e.payload,e.created_at,d.delivered_at IS NOT NULL AS delivered
                FROM outbox_deliveries d
                JOIN outbox_events e ON e.id=d.event_id
                JOIN outbox_consumers c ON c.consumer_key=d.consumer_key
                WHERE d.job_id=? AND d.consumer_key=? AND e.tenant_id=? AND c.event_types=CAST(? AS jsonb)
                FOR UPDATE OF d
                """,
                (rs, row) -> new Delivery(
                        new OutboxEvent(
                                rs.getString("id"),
                                rs.getString("tenant_id"),
                                rs.getString("event_type"),
                                rs.getString("reference"),
                                decoded(rs.getString("payload")),
                                rs.getObject("created_at", OffsetDateTime.class).toInstant()),
                        rs.getBoolean("delivered")),
                job.id(),
                consumer.key(),
                job.tenantId(),
                encodedTypes(consumer));
        if (rows.isEmpty()) throw new IllegalStateException("No outbox delivery for this job and workspace");
        var delivery = rows.getFirst();
        if (delivery.delivered()) return;
        consumer.receive(delivery.event());
        db.update("UPDATE outbox_deliveries SET delivered_at=clock_timestamp() WHERE job_id=?", job.id());
    }

    /**
     * MB-14a, operator metrics: deliveries across every workspace not yet handed to a job ({@code unrelayed}, with the
     * oldest capture time) and handed over but not yet delivered ({@code undelivered}). No event content.
     */
    public Map<String, Object> backlog() {
        // MB-1c: V120's platform_outbox_backlog alone counts across every workspace.
        return db.queryForMap("SELECT unrelayed, oldest_unrelayed_at, undelivered FROM platform_outbox_backlog()");
    }

    private String encodedTypes(OutboxConsumer consumer) {
        return json.valueToTree(consumer.eventTypes()).toString();
    }

    private JsonNode decoded(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored outbox data could not be decoded", e);
        }
    }
}
