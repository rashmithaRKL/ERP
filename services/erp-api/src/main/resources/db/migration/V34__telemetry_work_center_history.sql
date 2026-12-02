-- Match work-center filter and keyset order without scanning other work centers' observations.
CREATE INDEX telemetry_observations_machine_recent
    ON telemetry_observations(tenant_id, machine_id, received_at DESC, id DESC);
