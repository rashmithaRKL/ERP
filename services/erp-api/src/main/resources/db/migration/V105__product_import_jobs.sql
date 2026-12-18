-- V105 Bakery POS Phase 2 product intake: chunked background imports of large product files (CSV, XLSX or pasted
-- spreadsheet cells) on the V86 job queue. A job keeps every data row of its file; each background job processes the
-- next chunk of PENDING rows in one transaction, so a crash or retry repeats a whole chunk or nothing. Rows that were
-- IMPORTED can never be processed again (trigger), which keeps items, stock and journals free of duplicates.

CREATE TABLE import_jobs (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    number text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('PRODUCTS')),
    file_name text NOT NULL CHECK (length(btrim(file_name)) BETWEEN 1 AND 200),
    file_format text NOT NULL CHECK (file_format IN ('CSV', 'XLSX', 'PASTE')),
    -- SHA-256 of the mapped table (the same file and mapping is started once per workspace).
    content_hash text NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    -- Column names after mapping, in file order (the failed-row export repeats them).
    columns jsonb NOT NULL CHECK (jsonb_typeof(columns) = 'array'),
    status text NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'COMPLETED_WITH_ERRORS', 'CANCELLED')),
    total_rows integer NOT NULL CHECK (total_rows > 0),
    imported_rows integer NOT NULL DEFAULT 0 CHECK (imported_rows >= 0),
    failed_rows integer NOT NULL DEFAULT 0 CHECK (failed_rows >= 0),
    cancelled_rows integer NOT NULL DEFAULT 0 CHECK (cancelled_rows >= 0),
    -- Opening stock value posted so far (debit inventory, credit OPENING_EQUITY).
    opening_value numeric(20,6) NOT NULL DEFAULT 0 CHECK (opening_value >= 0),
    -- Sequence of the background job of the next chunk (its deduplication key); retries continue the sequence.
    chunks integer NOT NULL DEFAULT 0 CHECK (chunks >= 0),
    retries integer NOT NULL DEFAULT 0 CHECK (retries >= 0),
    background_job_id uuid REFERENCES background_jobs(id),
    created_by text NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    cancelled_by text REFERENCES users(id),
    cancelled_at timestamptz,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    UNIQUE (tenant_id, kind, content_hash),
    CHECK (imported_rows + failed_rows + cancelled_rows <= total_rows),
    CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL)),
    CHECK ((cancelled_by IS NULL) = (cancelled_at IS NULL)),
    CHECK ((status IN ('COMPLETED', 'COMPLETED_WITH_ERRORS', 'CANCELLED')) = (finished_at IS NOT NULL))
);
CREATE INDEX import_jobs_tenant_created ON import_jobs(tenant_id, created_at DESC, id DESC);

CREATE TABLE import_job_rows (
    tenant_id text NOT NULL,
    job_id text NOT NULL,
    -- Spreadsheet row number (the header is row 1).
    line integer NOT NULL CHECK (line > 1),
    -- The row's stable key (lower-case SKU): its domain commands use idempotency keys derived from job and line.
    row_key text NOT NULL,
    cells jsonb NOT NULL CHECK (jsonb_typeof(cells) = 'object'),
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'IMPORTED', 'FAILED', 'CANCELLED')),
    error_column text,
    error_message text,
    -- What the row created: item id, SKU, lot id.
    result jsonb,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, job_id, line),
    FOREIGN KEY (tenant_id, job_id) REFERENCES import_jobs(tenant_id, id),
    CHECK ((status = 'FAILED') = (error_message IS NOT NULL)),
    CHECK ((status = 'IMPORTED') = (result IS NOT NULL))
);
CREATE INDEX import_job_rows_status ON import_job_rows(tenant_id, job_id, status, line);

-- An imported row is history: it is never reset, re-run or deleted.
CREATE FUNCTION import_job_rows_imported_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status = 'IMPORTED' THEN
    RAISE EXCEPTION 'An imported row cannot be changed or processed again';
  END IF;
  IF TG_OP = 'DELETE' THEN
    RETURN OLD;
  END IF;
  RETURN NEW;
END; $$;
CREATE TRIGGER import_job_rows_imported_guard BEFORE UPDATE OR DELETE ON import_job_rows
  FOR EACH ROW EXECUTE FUNCTION import_job_rows_imported_guard();
