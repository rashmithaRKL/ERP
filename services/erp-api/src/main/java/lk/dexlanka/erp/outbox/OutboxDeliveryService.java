package lk.dexlanka.erp.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.Map;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Links each captured event to one durable job for one consumer and records successful delivery. */
@Service
public class OutboxDeliveryService {
    private static final int RELAY_BATCH_SIZE = 50;
    private static final int MAX_ATTEMPTS = 5;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final BackgroundJobQueue jobs;

    OutboxDeliveryService(JdbcTemplate db, ObjectMapper json, BackgroundJobQueue jobs) {
        this.db = db;
        this.json = json;
        this.jobs = jobs;
    }

    private record Pending(String eventId, String tenantId, OffsetDateTime capturedAt) {}

    private record Delivery(OutboxEvent event, boolean delivered) {}

    /** Register the consumer and enqueue a bounded batch in the same transaction. */
    @Transactional
    int relay(OutboxConsumer consumer) {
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
                RELAY_BATCH_SIZE);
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

    /** A replay sees the receipt. Local effects, receipt and job success commit together. */
    @Transactional(propagation = Propagation.MANDATORY)
    void deliver(OutboxConsumer consumer, BackgroundJob job) {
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
        return db.queryForMap("""
                SELECT count(*) FILTER (WHERE job_id IS NULL) AS unrelayed,
                       min(captured_at) FILTER (WHERE job_id IS NULL) AS oldest_unrelayed_at,
                       count(*) FILTER (WHERE job_id IS NOT NULL) AS undelivered
                FROM outbox_deliveries WHERE delivered_at IS NULL
                """);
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
