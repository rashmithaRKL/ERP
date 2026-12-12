package lk.dexlanka.erp.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/** An original ERP event. The ID stays stable through every delivery attempt. */
public record OutboxEvent(
        String id, String tenantId, String type, String reference, JsonNode payload, Instant recordedAt) {}
