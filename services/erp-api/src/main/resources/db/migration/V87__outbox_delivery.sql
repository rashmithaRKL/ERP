-- Registered server workers declare their event types before producers publish them.
CREATE TABLE outbox_consumers (
    consumer_key text PRIMARY KEY CHECK (consumer_key ~ '^[A-Z][A-Z0-9_]{0,72}$'),
    event_types jsonb NOT NULL CHECK (jsonb_typeof(event_types) = 'array' AND jsonb_array_length(event_types) > 0)
);

CREATE INDEX outbox_consumers_event_types ON outbox_consumers USING gin(event_types);

CREATE TABLE outbox_deliveries (
    consumer_key text NOT NULL REFERENCES outbox_consumers(consumer_key),
    event_id text NOT NULL REFERENCES outbox_events(id),
    captured_at timestamptz NOT NULL,
    job_id uuid UNIQUE REFERENCES background_jobs(id),
    delivered_at timestamptz,
    PRIMARY KEY (consumer_key, event_id),
    CHECK (delivered_at IS NULL OR job_id IS NOT NULL)
);

CREATE INDEX outbox_deliveries_ready ON outbox_deliveries(consumer_key, captured_at, event_id) WHERE job_id IS NULL;
CREATE INDEX outbox_deliveries_event ON outbox_deliveries(event_id);

-- Capture in the producer transaction so a rollback or a stopped relay never loses a committed event.
CREATE FUNCTION capture_outbox_deliveries() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO outbox_deliveries(consumer_key, event_id, captured_at)
    SELECT c.consumer_key, NEW.id, NEW.created_at
    FROM outbox_consumers c
    WHERE c.event_types ? NEW.event_type;
    RETURN NEW;
END;
$$;

CREATE TRIGGER outbox_capture_deliveries AFTER INSERT ON outbox_events
    FOR EACH ROW EXECUTE FUNCTION capture_outbox_deliveries();
