-- V123: Phase A offline-first till. A till keeps selling through a network outage: while online it holds an offline
-- pack (catalogue, prices, tax, cash and card methods, unit codes, its shift) and a block of offline receipt numbers
-- reserved from the server; offline sales print at once and wait in the browser until the network is back, when they
-- are imported in order through POST /api/pos/offline/sales. Conflicts never drop a sale: they are flagged for the
-- POS manager (Offline sync review). docs/security/OFFLINE_TILL.md describes the threat model.
--
-- * pos_offline_blocks: a range of offline receipt numbers of one register, reserved for one device and user while
--   online. Ranges of a register never overlap and are never deleted, so an offline number is used at most once and
--   its gaps can be checked. The device reports the last number it used and how many sales wait in its queue.
-- * pos_offline_sales: every offline sale received, as rung up (payload), with its conflicts and review state. POSTED
--   names the pos_sales row it became; HELD waits for a manager (its shift was closed meanwhile, or it could not be
--   posted as sold).
-- * pos_sales gains the offline series: an imported sale has offline_no (and offline_sold_at, the device's time)
--   instead of a receipt_no of the register's online counter, so online numbers stay gap-free and offline numbers
--   (<prefix>-O-000001) never collide with them. settled_after_close marks a held sale a manager posted after its
--   shift was counted: it stays in that shift and business date, and its cash settles the over the count recorded
--   (CASH_OVER_SHORT), so the counted drawer (the till's expected cash and the daily reconciliation) leaves it out.
--
-- Both new tables have the V120 tenant policy and a truncate guard; their protect_* triggers allow only the
-- lifecycle below.

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ pos_sales: the offline series

ALTER TABLE pos_sales ALTER COLUMN receipt_no DROP NOT NULL;
ALTER TABLE pos_sales ADD COLUMN offline_no bigint CHECK (offline_no > 0);
ALTER TABLE pos_sales ADD COLUMN offline_sold_at timestamptz;
ALTER TABLE pos_sales ADD COLUMN settled_after_close boolean NOT NULL DEFAULT false;
ALTER TABLE pos_sales ADD CONSTRAINT pos_sales_one_series CHECK ((receipt_no IS NULL) = (offline_no IS NOT NULL));
ALTER TABLE pos_sales ADD CONSTRAINT pos_sales_offline_time CHECK ((offline_no IS NULL) = (offline_sold_at IS NULL));
ALTER TABLE pos_sales ADD CONSTRAINT pos_sales_after_close_offline CHECK (NOT settled_after_close OR offline_no IS NOT NULL);
CREATE UNIQUE INDEX pos_sales_offline_no ON pos_sales(tenant_id, register_id, offline_no) WHERE offline_no IS NOT NULL;

CREATE FUNCTION protect_pos_sale_offline() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.offline_no, NEW.offline_sold_at, NEW.settled_after_close)
     IS DISTINCT FROM (OLD.offline_no, OLD.offline_sold_at, OLD.settled_after_close) THEN
    RAISE EXCEPTION 'Receipt % keeps its offline number and time', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_sales_offline_fixed BEFORE UPDATE ON pos_sales FOR EACH ROW EXECUTE FUNCTION protect_pos_sale_offline();

-- ------------------------------------------------------------------ offline receipt blocks

CREATE TABLE pos_offline_blocks (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  device_id text NOT NULL CHECK (device_id ~ '^[A-Za-z0-9_-]{8,64}$'),
  reserved_by text NOT NULL,
  first_no bigint NOT NULL CHECK (first_no > 0),
  last_no bigint NOT NULL,
  status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
  reserved_at timestamptz NOT NULL DEFAULT now(),
  retired_at timestamptz,
  last_used_no bigint,
  queued integer NOT NULL DEFAULT 0 CHECK (queued >= 0),
  reported_at timestamptz,
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, register_id, first_no),
  CONSTRAINT pos_offline_blocks_range CHECK (last_no >= first_no AND last_no - first_no < 1000),
  CONSTRAINT pos_offline_blocks_used CHECK (last_used_no IS NULL OR last_used_no BETWEEN first_no AND last_no),
  CONSTRAINT pos_offline_blocks_retired CHECK ((status = 'RETIRED') = (retired_at IS NOT NULL)),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, reserved_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX pos_offline_blocks_device ON pos_offline_blocks(tenant_id, register_id, device_id, status);

-- Blocks are never deleted; a block keeps its register, device, owner and range; it only retires once; the number the
-- device reports as last used only moves forward; a new block never overlaps an existing block of its register.
CREATE FUNCTION protect_pos_offline_block() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Offline receipt block %-% is a permanent record', OLD.first_no, OLD.last_no;
  END IF;
  IF TG_OP = 'INSERT' THEN
    IF NEW.status <> 'ACTIVE' OR NEW.last_used_no IS NOT NULL THEN
      RAISE EXCEPTION 'An offline receipt block starts active and unused';
    END IF;
    IF EXISTS (SELECT 1 FROM pos_offline_blocks b WHERE b.tenant_id = NEW.tenant_id AND b.register_id = NEW.register_id
               AND b.first_no <= NEW.last_no AND NEW.first_no <= b.last_no) THEN
      RAISE EXCEPTION 'Offline receipt numbers %-% are already reserved on this register', NEW.first_no, NEW.last_no;
    END IF;
    RETURN NEW;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.register_id, NEW.device_id, NEW.reserved_by, NEW.first_no, NEW.last_no, NEW.reserved_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.register_id, OLD.device_id, OLD.reserved_by, OLD.first_no, OLD.last_no, OLD.reserved_at) THEN
    RAISE EXCEPTION 'Offline receipt block %-% keeps its register, device, owner and range', OLD.first_no, OLD.last_no;
  END IF;
  IF OLD.status = 'RETIRED' AND (NEW.status, NEW.retired_at) IS DISTINCT FROM (OLD.status, OLD.retired_at) THEN
    RAISE EXCEPTION 'Offline receipt block %-% is retired', OLD.first_no, OLD.last_no;
  END IF;
  IF NEW.last_used_no IS DISTINCT FROM OLD.last_used_no
     AND (NEW.last_used_no IS NULL OR (OLD.last_used_no IS NOT NULL AND NEW.last_used_no < OLD.last_used_no)) THEN
    RAISE EXCEPTION 'The last used offline number of block %-% only moves forward', OLD.first_no, OLD.last_no;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_offline_blocks_guard BEFORE INSERT OR UPDATE OR DELETE ON pos_offline_blocks
  FOR EACH ROW EXECUTE FUNCTION protect_pos_offline_block();
CREATE TRIGGER pos_offline_blocks_truncate_guard BEFORE TRUNCATE ON pos_offline_blocks
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

ALTER TABLE pos_offline_blocks ENABLE ROW LEVEL SECURITY;
ALTER TABLE pos_offline_blocks FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON pos_offline_blocks
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ offline sales received

CREATE TABLE pos_offline_sales (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  register_id text NOT NULL,
  block_id text NOT NULL,
  session_id text NOT NULL,
  offline_no bigint NOT NULL CHECK (offline_no > 0),
  number text NOT NULL CHECK (length(number) BETWEEN 3 AND 40),
  device_id text NOT NULL,
  cashier_id text NOT NULL,
  sold_at timestamptz NOT NULL,
  business_date date NOT NULL,
  pack_version text NOT NULL CHECK (length(pack_version) BETWEEN 1 AND 80),
  total_amount numeric(20,6) NOT NULL CHECK (total_amount > 0),
  payload jsonb NOT NULL,
  status text NOT NULL CHECK (status IN ('POSTED', 'HELD')),
  sale_id text,
  conflicts jsonb NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(conflicts) = 'array'),
  review_status text NOT NULL CHECK (review_status IN ('NONE', 'OPEN', 'RESOLVED')),
  received_by text NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  posted_at timestamptz,
  posted_by text,
  resolved_by text,
  resolved_at timestamptz,
  resolution_note text CHECK (resolution_note IS NULL OR length(resolution_note) <= 500),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, register_id, offline_no),
  UNIQUE (tenant_id, number),
  UNIQUE (tenant_id, sale_id),
  CONSTRAINT pos_offline_sales_posted CHECK ((status = 'POSTED') = (sale_id IS NOT NULL AND posted_at IS NOT NULL)),
  CONSTRAINT pos_offline_sales_held_reviewed CHECK (status = 'POSTED' OR review_status <> 'NONE'),
  CONSTRAINT pos_offline_sales_dismissed CHECK (status = 'POSTED' OR review_status <> 'RESOLVED' OR resolution_note IS NOT NULL),
  CONSTRAINT pos_offline_sales_resolved CHECK (
    (review_status = 'RESOLVED') = (resolved_at IS NOT NULL AND resolved_by IS NOT NULL)),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
  FOREIGN KEY (tenant_id, block_id) REFERENCES pos_offline_blocks(tenant_id, id),
  FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
  FOREIGN KEY (tenant_id, cashier_id) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
  FOREIGN KEY (tenant_id, received_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, posted_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, resolved_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX pos_offline_sales_review ON pos_offline_sales(tenant_id, review_status, received_at DESC);
CREATE INDEX pos_offline_sales_session ON pos_offline_sales(tenant_id, session_id);

-- Received offline sales are never deleted and keep what was rung up; a HELD sale is posted once, or resolved
-- without posting (with a note: a duplicate rung up again online, say); the review opens and resolves once; the
-- conflicts change only while the review is open.
CREATE FUNCTION protect_pos_offline_sale() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Offline sale % is a permanent record', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.register_id, NEW.block_id, NEW.session_id, NEW.offline_no, NEW.number, NEW.device_id,
      NEW.cashier_id, NEW.sold_at, NEW.business_date, NEW.pack_version, NEW.total_amount, NEW.payload, NEW.received_by,
      NEW.received_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.register_id, OLD.block_id, OLD.session_id, OLD.offline_no, OLD.number, OLD.device_id,
      OLD.cashier_id, OLD.sold_at, OLD.business_date, OLD.pack_version, OLD.total_amount, OLD.payload, OLD.received_by,
      OLD.received_at) THEN
    RAISE EXCEPTION 'Offline sale % keeps what was rung up', OLD.number;
  END IF;
  IF OLD.status = 'POSTED' AND (NEW.status, NEW.sale_id, NEW.posted_at, NEW.posted_by)
     IS DISTINCT FROM (OLD.status, OLD.sale_id, OLD.posted_at, OLD.posted_by) THEN
    RAISE EXCEPTION 'Offline sale % is posted', OLD.number;
  END IF;
  IF OLD.review_status = 'RESOLVED' AND (NEW.review_status, NEW.resolved_by, NEW.resolved_at, NEW.resolution_note, NEW.conflicts)
     IS DISTINCT FROM (OLD.review_status, OLD.resolved_by, OLD.resolved_at, OLD.resolution_note, OLD.conflicts) THEN
    RAISE EXCEPTION 'The review of offline sale % is resolved', OLD.number;
  END IF;
  IF OLD.review_status = 'RESOLVED' AND NEW.status IS DISTINCT FROM OLD.status THEN
    RAISE EXCEPTION 'Offline sale % was resolved without posting', OLD.number;
  END IF;
  IF OLD.review_status = 'OPEN' AND NEW.review_status = 'NONE' THEN
    RAISE EXCEPTION 'The review of offline sale % stays open until it is resolved', OLD.number;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pos_offline_sales_guard BEFORE UPDATE OR DELETE ON pos_offline_sales
  FOR EACH ROW EXECUTE FUNCTION protect_pos_offline_sale();
CREATE TRIGGER pos_offline_sales_truncate_guard BEFORE TRUNCATE ON pos_offline_sales
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

ALTER TABLE pos_offline_sales ENABLE ROW LEVEL SECURITY;
ALTER TABLE pos_offline_sales FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON pos_offline_sales
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
