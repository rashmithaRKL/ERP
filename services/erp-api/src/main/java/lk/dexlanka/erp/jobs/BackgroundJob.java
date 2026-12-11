package lk.dexlanka.erp.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;

/** A job request owned by one workspace, with a stable ID across attempts. */
public record BackgroundJob(UUID id, String tenantId, String kind, JsonNode payload, int attempt) {}
