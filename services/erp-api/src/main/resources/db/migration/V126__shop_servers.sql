-- V126: Phase A3 hybrid shop server. A shop PC on the LAN runs the packaged application in shop-server mode
-- (app.edge.enabled): the tills of the shop use it as their server; it forwards everything to the cloud workspace
-- while the internet works and keeps the tills selling when it does not, then forwards the sales it accepted to the
-- V123 offline import in order with the tills' own idempotency keys. docs/deployment/SHOP_SERVER.md has the design and
-- the threat model.
--
-- Cloud side (workspace data, V120 tenant policy on each table):
-- * shop_servers: one per site (factory) and workspace while not revoked. An administrator creates it and receives a
--   one-time pairing code (only its SHA-256 is kept, 24 hours); the shop server exchanges the code for its device
--   credential (only the SHA-256 is kept; revoking clears it and every request with it fails). The shop server's
--   reports (heartbeat, version, queue) and the cloud's own view of it (connectivity, offline since) live on the row.
-- * shop_server_blocks: the V123 offline receipt blocks the cloud reserved for a shop server, one register each. Its
--   tills number their offline sales from sub-ranges of these blocks; the V123 import accepts a forwarded sale
--   numbered in a block of the forwarding shop server.
-- * shop_server_syncs and shop_server_forwards: each forwarding run of a shop server and the offline sales it brought,
--   so the cloud can say "37 offline sales synced, 2 need review" from its own records.
--
-- Shop-server side (edge_* tables): the shop server's own database runs the same migrations; these tables hold its
-- link to the cloud, the cached offline packs and blocks of its registers, the sales the tills handed to it, the unit
-- codes reserved across the shop's tills and the sessions it may recognise while the cloud is unreachable. They stay
-- empty in a cloud database and hold no workspace column: a shop server serves exactly one workspace and site.

SET LOCAL lock_timeout = '30s';

-- ------------------------------------------------------------------ shop servers (cloud)

CREATE TABLE shop_servers (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  site_id text NOT NULL,
  name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 80),
  status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PAIRED', 'REVOKED')),
  pairing_hash text CHECK (pairing_hash IS NULL OR pairing_hash ~ '^[0-9a-f]{64}$'),
  pairing_expires_at timestamptz,
  credential_hash text CHECK (credential_hash IS NULL OR credential_hash ~ '^[0-9a-f]{64}$'),
  paired_at timestamptz,
  paired_host text CHECK (paired_host IS NULL OR length(paired_host) <= 120),
  revoked_at timestamptz,
  revoked_by text,
  revoke_reason text CHECK (revoke_reason IS NULL OR length(revoke_reason) <= 300),
  created_by text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  last_heartbeat_at timestamptz,
  last_address text CHECK (last_address IS NULL OR length(last_address) <= 64),
  version text CHECK (version IS NULL OR length(version) <= 40),
  queue_length integer NOT NULL DEFAULT 0 CHECK (queue_length >= 0),
  oldest_queued_at timestamptz,
  cloud_offline_since timestamptz,
  connectivity text NOT NULL DEFAULT 'UNKNOWN' CHECK (connectivity IN ('UNKNOWN', 'ONLINE', 'OFFLINE')),
  offline_since timestamptz,
  watch_seq integer NOT NULL DEFAULT 0 CHECK (watch_seq >= 0),
  watch_pending boolean NOT NULL DEFAULT false,
  last_sync_at timestamptz,
  UNIQUE (tenant_id, id),
  CONSTRAINT shop_servers_pairing CHECK (pairing_hash IS NULL OR (status = 'PENDING' AND pairing_expires_at IS NOT NULL)),
  CONSTRAINT shop_servers_credential CHECK ((status = 'PAIRED') = (credential_hash IS NOT NULL)),
  CONSTRAINT shop_servers_paired CHECK (status = 'PENDING' OR paired_at IS NOT NULL OR status = 'REVOKED'),
  CONSTRAINT shop_servers_revoked CHECK ((status = 'REVOKED') = (revoked_at IS NOT NULL AND revoked_by IS NOT NULL)),
  CONSTRAINT shop_servers_offline CHECK ((connectivity = 'OFFLINE') = (offline_since IS NOT NULL)),
  FOREIGN KEY (tenant_id, site_id) REFERENCES factories(tenant_id, id),
  FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, revoked_by) REFERENCES users(tenant_id, id)
);
CREATE UNIQUE INDEX shop_servers_one_per_site ON shop_servers(tenant_id, site_id) WHERE status <> 'REVOKED';
CREATE UNIQUE INDEX shop_servers_name ON shop_servers(tenant_id, lower(btrim(name))) WHERE status <> 'REVOKED';

-- Shop servers are never deleted; one keeps its workspace, site and creator; a revoked one is final; a credential is
-- set only by pairing and cleared only by revoking.
CREATE FUNCTION protect_shop_server() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Shop server % is a permanent record; revoke it instead', OLD.name;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.site_id, NEW.created_by, NEW.created_at)
     IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.site_id, OLD.created_by, OLD.created_at) THEN
    RAISE EXCEPTION 'Shop server % keeps its site and creator', OLD.name;
  END IF;
  IF OLD.status = 'REVOKED' AND (NEW.status, NEW.credential_hash, NEW.pairing_hash, NEW.revoked_at, NEW.revoked_by)
     IS DISTINCT FROM (OLD.status, OLD.credential_hash, OLD.pairing_hash, OLD.revoked_at, OLD.revoked_by) THEN
    RAISE EXCEPTION 'Shop server % is revoked; create a new one', OLD.name;
  END IF;
  IF OLD.status = 'PAIRED' AND NEW.status = 'PENDING' THEN
    RAISE EXCEPTION 'Shop server % is paired; revoke it and create a new one to pair another computer', OLD.name;
  END IF;
  IF OLD.status = 'PAIRED' AND NEW.status = 'PAIRED' AND NEW.credential_hash IS DISTINCT FROM OLD.credential_hash THEN
    RAISE EXCEPTION 'The credential of shop server % changes only by pairing or revoking', OLD.name;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER shop_servers_guard BEFORE UPDATE OR DELETE ON shop_servers
  FOR EACH ROW EXECUTE FUNCTION protect_shop_server();
CREATE TRIGGER shop_servers_truncate_guard BEFORE TRUNCATE ON shop_servers
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

ALTER TABLE shop_servers ENABLE ROW LEVEL SECURITY;
ALTER TABLE shop_servers FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON shop_servers
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ the V123 blocks a shop server holds

CREATE TABLE shop_server_blocks (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  shop_server_id text NOT NULL,
  block_id text NOT NULL,
  register_id text NOT NULL,
  reserved_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, block_id),
  FOREIGN KEY (tenant_id, shop_server_id) REFERENCES shop_servers(tenant_id, id),
  FOREIGN KEY (tenant_id, block_id) REFERENCES pos_offline_blocks(tenant_id, id),
  FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id)
);
CREATE INDEX shop_server_blocks_server ON shop_server_blocks(tenant_id, shop_server_id, register_id, reserved_at DESC);
CREATE TRIGGER shop_server_blocks_immutable BEFORE UPDATE OR DELETE ON shop_server_blocks
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER shop_server_blocks_truncate_guard BEFORE TRUNCATE ON shop_server_blocks
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

ALTER TABLE shop_server_blocks ENABLE ROW LEVEL SECURITY;
ALTER TABLE shop_server_blocks FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON shop_server_blocks
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ forwarding runs and what they brought

CREATE TABLE shop_server_syncs (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  shop_server_id text NOT NULL,
  run_key text NOT NULL CHECK (run_key ~ '^[A-Za-z0-9_-]{8,80}$'),
  status text NOT NULL DEFAULT 'RUNNING' CHECK (status IN ('RUNNING', 'FINISHED')),
  started_at timestamptz NOT NULL DEFAULT now(),
  finished_at timestamptz,
  offline_since timestamptz,
  sent integer NOT NULL DEFAULT 0 CHECK (sent >= 0),
  posted integer NOT NULL DEFAULT 0 CHECK (posted >= 0),
  flagged integer NOT NULL DEFAULT 0 CHECK (flagged >= 0),
  held integer NOT NULL DEFAULT 0 CHECK (held >= 0),
  refused integer NOT NULL DEFAULT 0 CHECK (refused >= 0),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, shop_server_id, run_key),
  CONSTRAINT shop_server_syncs_finished CHECK ((status = 'FINISHED') = (finished_at IS NOT NULL)),
  FOREIGN KEY (tenant_id, shop_server_id) REFERENCES shop_servers(tenant_id, id)
);
CREATE INDEX shop_server_syncs_recent ON shop_server_syncs(tenant_id, shop_server_id, started_at DESC);

-- A finished run is history.
CREATE FUNCTION protect_shop_server_sync() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' OR OLD.status = 'FINISHED' THEN
    RAISE EXCEPTION 'Posted history is immutable; use a compensating transaction';
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.shop_server_id, NEW.run_key, NEW.started_at)
     IS DISTINCT FROM (OLD.id, OLD.tenant_id, OLD.shop_server_id, OLD.run_key, OLD.started_at) THEN
    RAISE EXCEPTION 'A shop server sync keeps its server, key and start';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER shop_server_syncs_guard BEFORE UPDATE OR DELETE ON shop_server_syncs
  FOR EACH ROW EXECUTE FUNCTION protect_shop_server_sync();
CREATE TRIGGER shop_server_syncs_truncate_guard BEFORE TRUNCATE ON shop_server_syncs
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

ALTER TABLE shop_server_syncs ENABLE ROW LEVEL SECURITY;
ALTER TABLE shop_server_syncs FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON shop_server_syncs
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE shop_server_forwards (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  shop_server_id text NOT NULL,
  sync_id text NOT NULL,
  offline_sale_id text NOT NULL,
  forwarded_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, id),
  UNIQUE (tenant_id, offline_sale_id),
  FOREIGN KEY (tenant_id, shop_server_id) REFERENCES shop_servers(tenant_id, id),
  FOREIGN KEY (tenant_id, sync_id) REFERENCES shop_server_syncs(tenant_id, id),
  FOREIGN KEY (tenant_id, offline_sale_id) REFERENCES pos_offline_sales(tenant_id, id)
);
CREATE INDEX shop_server_forwards_sync ON shop_server_forwards(tenant_id, sync_id);
CREATE TRIGGER shop_server_forwards_immutable BEFORE UPDATE OR DELETE ON shop_server_forwards
  FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER shop_server_forwards_truncate_guard BEFORE TRUNCATE ON shop_server_forwards
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

ALTER TABLE shop_server_forwards ENABLE ROW LEVEL SECURITY;
ALTER TABLE shop_server_forwards FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON shop_server_forwards
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ------------------------------------------------------------------ shop-server side (empty in the cloud)

-- The link to the cloud: one row once paired. The device credential itself is a file in the shop server's data
-- folder, never a column.
CREATE TABLE edge_link (
  id integer PRIMARY KEY CHECK (id = 1),
  shop_server_id text NOT NULL,
  workspace_id text NOT NULL,
  workspace_name text NOT NULL,
  server_name text NOT NULL,
  site_id text NOT NULL,
  site_name text NOT NULL,
  cloud_url text NOT NULL,
  paired_at timestamptz NOT NULL DEFAULT now(),
  cloud_state text NOT NULL DEFAULT 'ONLINE' CHECK (cloud_state IN ('ONLINE', 'OFFLINE', 'REVOKED')),
  cloud_offline_since timestamptz,
  last_contact_at timestamptz,
  last_heartbeat_at timestamptz,
  last_sync_at timestamptz,
  last_sync_summary text,
  min_version text,
  update_required boolean NOT NULL DEFAULT false,
  last_error text CHECK (last_error IS NULL OR length(last_error) <= 400)
);

-- Each register the shop server serves: its cached V123 offline pack (as the cloud built it) and the block of offline
-- receipt numbers the cloud reserved for the shop server, from which tills get sub-ranges.
CREATE TABLE edge_registers (
  register_id text PRIMARY KEY,
  code text NOT NULL,
  name text NOT NULL,
  receipt_prefix text NOT NULL,
  active boolean NOT NULL DEFAULT true,
  pack jsonb,
  pack_version text,
  pack_at timestamptz,
  block_id text,
  block_first bigint,
  block_last bigint,
  next_no bigint,
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT edge_registers_block CHECK (block_id IS NULL OR (block_first IS NOT NULL AND block_last >= block_first
    AND next_no BETWEEN block_first AND block_last + 1))
);

-- Sub-ranges of a register block handed to one till device and user.
CREATE TABLE edge_device_blocks (
  id text PRIMARY KEY,
  register_id text NOT NULL REFERENCES edge_registers(register_id),
  block_id text NOT NULL,
  device_id text NOT NULL CHECK (device_id ~ '^[A-Za-z0-9_-]{8,64}$'),
  user_id text NOT NULL,
  first_no bigint NOT NULL CHECK (first_no > 0),
  last_no bigint NOT NULL,
  status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
  last_used_no bigint,
  queued integer NOT NULL DEFAULT 0 CHECK (queued >= 0),
  reported_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT edge_device_blocks_range CHECK (last_no >= first_no),
  UNIQUE (register_id, first_no)
);
CREATE INDEX edge_device_blocks_device ON edge_device_blocks(register_id, device_id, user_id, status);

-- The sales the shop's tills handed to the shop server, in the order received; each forwarded once (the cloud's
-- idempotent import with the till's own key makes a repeat harmless).
CREATE TABLE edge_sales (
  id text PRIMARY KEY,
  seq bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
  register_id text NOT NULL,
  offline_no bigint NOT NULL CHECK (offline_no > 0),
  number text NOT NULL,
  idempotency_key text NOT NULL UNIQUE CHECK (idempotency_key ~ '^[a-zA-Z0-9_-]{8,120}$'),
  payload_hash text NOT NULL,
  cashier_id text NOT NULL,
  device_id text NOT NULL,
  body jsonb NOT NULL,
  total_amount numeric(20,6) NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'FORWARDED', 'REFUSED')),
  attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  forwarded_at timestamptz,
  result jsonb,
  last_error text CHECK (last_error IS NULL OR length(last_error) <= 400),
  UNIQUE (register_id, offline_no)
);
CREATE INDEX edge_sales_queue ON edge_sales(status, seq);

-- Unit codes (V122) reserved across every till of the shop: a code one till claimed for a sale cannot be sold on
-- another. A claim carries the sale's idempotency key; it binds when that sale arrives, and an unbound claim lapses at
-- expires_at (the cashier abandoned the cart).
CREATE TABLE edge_unit_claims (
  item_id text NOT NULL,
  serial text NOT NULL,
  register_id text NOT NULL,
  device_id text NOT NULL,
  user_id text NOT NULL,
  claim_key text NOT NULL,
  bound boolean NOT NULL DEFAULT false,
  claimed_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  PRIMARY KEY (item_id, serial)
);
CREATE INDEX edge_unit_claims_key ON edge_unit_claims(claim_key);

-- The workspace sessions the shop server saw signed in through it while the cloud answered (SHA-256 of the session
-- cookie and of its CSRF token, never the values), so it recognises the same tills while the cloud is unreachable.
CREATE TABLE edge_sessions (
  session_hash text PRIMARY KEY CHECK (session_hash ~ '^[0-9a-f]{64}$'),
  user_id text NOT NULL,
  user_name text NOT NULL,
  role text NOT NULL,
  csrf_hash text CHECK (csrf_hash IS NULL OR csrf_hash ~ '^[0-9a-f]{64}$'),
  seen_at timestamptz NOT NULL DEFAULT now()
);

-- Each forwarding run, for the health page.
CREATE TABLE edge_sync_runs (
  id text PRIMARY KEY,
  started_at timestamptz NOT NULL DEFAULT now(),
  finished_at timestamptz,
  sent integer NOT NULL DEFAULT 0,
  refused integer NOT NULL DEFAULT 0,
  summary text,
  error text CHECK (error IS NULL OR length(error) <= 400)
);
