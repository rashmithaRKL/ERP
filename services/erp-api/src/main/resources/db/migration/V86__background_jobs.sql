-- Tenant-local job requests and attempt history. No jobs are queued by the migration.
CREATE TABLE background_jobs (
    id uuid PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    kind text NOT NULL CHECK (kind ~ '^[A-Z][A-Z0-9_]{0,79}$'),
    deduplication_key text NOT NULL CHECK (length(deduplication_key) BETWEEN 1 AND 200),
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'DEAD')),
    attempts integer NOT NULL DEFAULT 0,
    max_attempts integer NOT NULL CHECK (max_attempts BETWEEN 1 AND 10),
    next_action_at timestamptz NOT NULL,
    lease_token uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, kind, deduplication_key),
    CHECK (attempts BETWEEN 0 AND max_attempts),
    CHECK ((status = 'RUNNING') = (lease_token IS NOT NULL))
);

-- For QUEUED jobs, next_action_at is the due time. For RUNNING jobs, it is the lease expiry.
CREATE INDEX background_jobs_ready ON background_jobs(kind, next_action_at, id)
    WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE background_job_runs (
    job_id uuid NOT NULL REFERENCES background_jobs(id) ON DELETE CASCADE,
    attempt integer NOT NULL CHECK (attempt > 0),
    outcome text NOT NULL CHECK (outcome IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'ABANDONED')),
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    failure_code text,
    PRIMARY KEY (job_id, attempt),
    CHECK ((outcome = 'RUNNING') = (finished_at IS NULL)),
    CHECK (failure_code IS NOT DISTINCT FROM CASE outcome
        WHEN 'FAILED' THEN 'HANDLER_FAILED' WHEN 'ABANDONED' THEN 'LEASE_EXPIRED' END)
);
