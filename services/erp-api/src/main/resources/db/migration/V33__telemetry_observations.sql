-- Administrator-imported work-center observations have their own append-only history.
CREATE TABLE telemetry_observations (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    machine_id text NOT NULL,
    source text NOT NULL CHECK (source ~ '^[A-Za-z0-9._-]{1,64}$'),
    event_id text NOT NULL CHECK (event_id ~ '^[A-Za-z0-9._-]{1,100}$'),
    observed_at timestamptz(6) NOT NULL,
    state text NOT NULL CHECK (state IN ('RUNNING', 'IDLE', 'STOPPED')),
    received_at timestamptz(6) NOT NULL DEFAULT clock_timestamp(),
    received_by text NOT NULL,
    UNIQUE (tenant_id, source, event_id),
    FOREIGN KEY (tenant_id, machine_id) REFERENCES machines(tenant_id, id),
    FOREIGN KEY (tenant_id, received_by) REFERENCES users(tenant_id, id)
);

CREATE INDEX telemetry_observations_recent ON telemetry_observations(tenant_id, received_at DESC, id DESC);

CREATE TRIGGER telemetry_observations_immutable
    BEFORE UPDATE OR DELETE ON telemetry_observations
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
