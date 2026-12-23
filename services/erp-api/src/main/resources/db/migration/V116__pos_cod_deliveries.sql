-- V116 (reserved as V107): Bakery POS cash on delivery.
--
-- A delivery owns one whole open V89/V115 pickup. Register, warehouse and customer come from that pickup, not from
-- client-supplied delivery fields. Planning, dispatch, failure, refusal, retry, cancellation and handback are
-- operational records: they never move the drawer, stock value or the ledger. DELIVERED records one ordinary POS sale
-- of the pickup (pos_cod_sales links it) whose balance after the advance is a COD tender on COD_RECEIVABLE. A
-- collection moves that balance to COURIER_CUSTODY; a remittance moves courier cash into a till (Dr POS_CASH, fees to
-- COURIER_FEES, variance to CASH_OVER_SHORT, Cr COURIER_CUSTODY). Every posted record is append-only history.

-- ------------------------------------------------------------------ accounts (V84 seed pattern)
CREATE FUNCTION seed_pos_cod_accounts(p_tenant text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO gl_accounts(id, tenant_id, code, name, type, contra, postable, system, description)
  VALUES (gen_random_uuid()::text, p_tenant, 'COD_RECEIVABLE', 'Cash on delivery receivable', 'ASSET', false, true, true,
          'Balances of delivered cash-on-delivery orders that the courier has not collected yet (V116)'),
         (gen_random_uuid()::text, p_tenant, 'COURIER_CUSTODY', 'Cash held by couriers', 'ASSET', false, true, true,
          'Cash on delivery collected by couriers and not yet handed over to a till (V116)'),
         (gen_random_uuid()::text, p_tenant, 'COURIER_FEES', 'Courier fees', 'EXPENSE', false, true, true,
          'Fees couriers keep from the cash on delivery they collected (V116)')
  ON CONFLICT (tenant_id, code) DO NOTHING;
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code IN ('COD_RECEIVABLE', 'COURIER_CUSTODY') AND g.parent_id IS NULL
    AND g.type = 'ASSET' AND p.tenant_id = p_tenant AND p.code = 'ASSETS' AND NOT p.postable AND p.type = 'ASSET';
  UPDATE gl_accounts g SET parent_id = p.id
  FROM gl_accounts p
  WHERE g.tenant_id = p_tenant AND g.code = 'COURIER_FEES' AND g.parent_id IS NULL AND g.type = 'EXPENSE'
    AND p.tenant_id = p_tenant AND p.code = 'EXPENSES' AND NOT p.postable AND p.type = 'EXPENSE';
END $$;

CREATE FUNCTION seed_tenant_pos_cod_accounts() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM seed_pos_cod_accounts(NEW.id);
  RETURN NULL;
END $$;
-- The name sorts after tenant_chart_of_accounts and tenant_pos_accounts, so the headers exist first.
CREATE TRIGGER tenant_pos_cod_accounts AFTER INSERT ON tenants
  FOR EACH ROW EXECUTE FUNCTION seed_tenant_pos_cod_accounts();
SELECT seed_pos_cod_accounts(id) FROM tenants;

-- ------------------------------------------------------------------ the system COD tender and its approval
-- COD is a system method (created on first use, never offered by the till) settling to COD_RECEIVABLE. Card and bank
-- methods may not settle to either COD account.
ALTER TABLE pos_payment_methods DROP CONSTRAINT pos_payment_methods_type_check;
ALTER TABLE pos_payment_methods ADD CONSTRAINT pos_payment_methods_type_check
    CHECK (type IN ('CASH', 'CARD', 'BANK', 'ON_ACCOUNT', 'STORE_CREDIT', 'COD'));
ALTER TABLE pos_payment_methods ADD CONSTRAINT pos_payment_methods_cod_account
    CHECK ((type = 'COD') = (account = 'COD_RECEIVABLE'));
ALTER TABLE pos_payment_methods ADD CONSTRAINT pos_payment_methods_courier_custody
    CHECK (account <> 'COURIER_CUSTODY');
ALTER TABLE pos_sale_tenders DROP CONSTRAINT pos_sale_tenders_type_check;
ALTER TABLE pos_sale_tenders ADD CONSTRAINT pos_sale_tenders_type_check
    CHECK (type IN ('CASH', 'CARD', 'BANK', 'ON_ACCOUNT', 'STORE_CREDIT', 'COD'));

ALTER TABLE pos_overrides DROP CONSTRAINT pos_overrides_action_check;
ALTER TABLE pos_overrides ADD CONSTRAINT pos_overrides_action_check
    CHECK (action IN ('DISCOUNT', 'PRICE_OVERRIDE', 'VOID_SALE', 'RETURN_NO_RECEIPT', 'RETURN_WITH_RECEIPT',
                      'CANCEL_PICKUP', 'CASH_OUT', 'NO_SALE', 'VOID_LINE', 'REFUND_TENDER_CHANGE', 'COD_REMITTANCE'));

-- ------------------------------------------------------------------ couriers and deliveries
CREATE TABLE pos_cod_couriers (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by text NOT NULL,
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);

CREATE UNIQUE INDEX pos_cod_courier_name ON pos_cod_couriers (tenant_id, lower(btrim(name)));

CREATE TABLE pos_cod_deliveries (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    pickup_id text NOT NULL,
    recipient text NOT NULL CHECK (length(btrim(recipient)) BETWEEN 1 AND 120),
    phone text NOT NULL CHECK (length(btrim(phone)) BETWEEN 1 AND 40),
    address text NOT NULL CHECK (length(btrim(address)) BETWEEN 1 AND 500),
    instructions text NOT NULL DEFAULT '' CHECK (length(instructions) <= 500),
    promised_at timestamp NOT NULL,
    goods_total numeric(20,2) NOT NULL CHECK (goods_total > 0),
    delivery_charge numeric(20,2) NOT NULL CHECK (delivery_charge >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    created_by text NOT NULL,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, pickup_id, id),
    FOREIGN KEY (tenant_id, pickup_id) REFERENCES pos_pickup_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX pos_cod_deliveries_due ON pos_cod_deliveries (tenant_id, promised_at, id);
ALTER TABLE pos_pickup_orders ADD CONSTRAINT pos_cod_pickup_assignment
    FOREIGN KEY (tenant_id, id, cod_delivery_id) REFERENCES pos_cod_deliveries(tenant_id, pickup_id, id);

CREATE FUNCTION check_pos_cod_plan() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE pos_pickup_orders p SET cod_delivery_id=NEW.id, version=p.version+1
    FROM pos_registers r
    WHERE p.tenant_id=NEW.tenant_id AND p.id=NEW.pickup_id AND p.status='OPEN' AND r.active
      AND r.tenant_id=p.tenant_id AND r.id=p.register_id AND r.warehouse_id=p.warehouse_id
      AND p.cod_delivery_id IS NULL
      AND (p.expires_at IS NULL OR p.expires_at > (clock_timestamp() AT TIME ZONE 'Asia/Colombo'));
    IF NOT FOUND THEN
        RAISE EXCEPTION 'A delivery requires an open pickup at its original warehouse';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_plan_check AFTER INSERT ON pos_cod_deliveries
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_plan();

-- No event means PLANNED. Event 1 fixes the courier and tracking reference. A retry is a
-- further attempt by that courier, never a second handover. Neither refusal nor failure
-- releases custody. A full handback or pre-dispatch cancellation restores pickup ownership;
-- DELIVERED ends it too, in the transaction that sells and collects the pickup.
CREATE TABLE pos_cod_events (
    tenant_id text NOT NULL,
    delivery_id text NOT NULL,
    event_no integer NOT NULL CHECK (event_no > 0),
    status text NOT NULL CHECK (status IN ('DISPATCHED', 'FAILED', 'REFUSED', 'CANCELLED', 'RETURNED', 'DELIVERED')),
    courier_id text,
    tracking text CHECK (length(btrim(tracking)) BETWEEN 1 AND 120),
    reason text CHECK (length(btrim(reason)) BETWEEN 3 AND 400),
    proof text CHECK (length(btrim(proof)) BETWEEN 1 AND 120),
    occurred_at timestamp NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now(),
    recorded_by text NOT NULL,
    recorded_txid bigint NOT NULL,
    PRIMARY KEY (tenant_id, delivery_id, event_no),
    CHECK ((event_no = 1 AND status='DISPATCHED') = (courier_id IS NOT NULL)),
    CHECK ((event_no = 1 AND status='DISPATCHED') = (tracking IS NOT NULL)),
    CHECK ((status IN ('DISPATCHED', 'DELIVERED')) = (reason IS NULL)),
    CHECK (proof IS NULL OR status = 'DELIVERED'),
    FOREIGN KEY (tenant_id, delivery_id) REFERENCES pos_cod_deliveries(tenant_id, id),
    FOREIGN KEY (tenant_id, courier_id) REFERENCES pos_cod_couriers(tenant_id, id),
    FOREIGN KEY (tenant_id, recorded_by) REFERENCES users(tenant_id, id)
);
CREATE UNIQUE INDEX pos_cod_tracking ON pos_cod_events (tenant_id, courier_id, lower(btrim(tracking)))
    WHERE event_no = 1;

CREATE FUNCTION check_pos_cod_event() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    planned_at timestamp;
    previous_event pos_cod_events%ROWTYPE;
BEGIN
    SELECT d.created_at AT TIME ZONE 'Asia/Colombo' INTO planned_at
    FROM pos_cod_deliveries d
    JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
    WHERE d.tenant_id=NEW.tenant_id AND d.id=NEW.delivery_id AND p.status='OPEN' AND p.cod_delivery_id=d.id
    FOR UPDATE OF p,d;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'A delivery attempt requires an open pickup';
    END IF;
    SELECT * INTO previous_event FROM pos_cod_events
    WHERE tenant_id=NEW.tenant_id AND delivery_id=NEW.delivery_id
    ORDER BY event_no DESC LIMIT 1;
    IF NEW.event_no <> COALESCE(previous_event.event_no,0)+1
       OR NOT (CASE COALESCE(previous_event.status,'PLANNED')
           WHEN 'PLANNED' THEN NEW.status IN ('DISPATCHED','CANCELLED')
           WHEN 'DISPATCHED' THEN NEW.status IN ('FAILED','REFUSED','DELIVERED')
           WHEN 'FAILED' THEN NEW.status IN ('DISPATCHED','RETURNED')
           WHEN 'REFUSED' THEN NEW.status IN ('DISPATCHED','RETURNED')
           ELSE false END)
       OR NEW.occurred_at < COALESCE(previous_event.occurred_at, date_trunc('minute',planned_at))
       OR NEW.occurred_at > (clock_timestamp() AT TIME ZONE 'Asia/Colombo') THEN
        RAISE EXCEPTION 'Invalid COD delivery transition or time';
    END IF;
    NEW.recorded_txid := txid_current();
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_event_check BEFORE INSERT ON pos_cod_events
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_event();

CREATE FUNCTION release_pos_cod_assignment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE pos_pickup_orders SET cod_delivery_id=NULL, version=version+1
    WHERE tenant_id=NEW.tenant_id AND cod_delivery_id=NEW.delivery_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'This pickup is no longer assigned to the delivery';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_release AFTER INSERT ON pos_cod_events
    FOR EACH ROW WHEN (NEW.status IN ('CANCELLED','RETURNED','DELIVERED'))
    EXECUTE FUNCTION release_pos_cod_assignment();

-- Snapshot the remaining sales units even for made-to-order cakes with no stock lots.
-- Whole bookings use the saved cart line number until stable partial collection IDs are available.
CREATE TABLE pos_cod_handover_lines (
    tenant_id text NOT NULL,
    delivery_id text NOT NULL,
    dispatch_no integer NOT NULL DEFAULT 1 CHECK (dispatch_no=1),
    pickup_line_id text NOT NULL CHECK (length(btrim(pickup_line_id)) BETWEEN 1 AND 80),
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (tenant_id, delivery_id, pickup_line_id),
    FOREIGN KEY (tenant_id, delivery_id, dispatch_no) REFERENCES pos_cod_events(tenant_id, delivery_id, event_no)
);

-- A kit line can have several component lots, each in that component's base unit.
-- Keep the permanent lot reference even after the original reservation is consumed.
CREATE TABLE pos_cod_custody (
    tenant_id text NOT NULL,
    delivery_id text NOT NULL,
    pickup_line_id text NOT NULL,
    lot_id text NOT NULL,
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (tenant_id, delivery_id, pickup_line_id, lot_id),
    FOREIGN KEY (tenant_id, delivery_id, pickup_line_id)
        REFERENCES pos_cod_handover_lines(tenant_id, delivery_id, pickup_line_id),
    FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id)
);

-- Keep the initial manifest sealed after dispatch. A retry cannot add lines or lots.
CREATE FUNCTION check_pos_cod_manifest() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pos_cod_events e
        WHERE e.tenant_id=NEW.tenant_id AND e.delivery_id=NEW.delivery_id
          AND e.event_no=1 AND e.status='DISPATCHED' AND e.recorded_txid=txid_current()
    ) THEN
        RAISE EXCEPTION 'Record the goods in the initial COD handover transaction';
    END IF;
    IF TG_TABLE_NAME='pos_cod_handover_lines' THEN
        RETURN NEW;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pos_cod_deliveries d
        JOIN pos_pickup_orders p ON p.tenant_id=d.tenant_id AND p.id=d.pickup_id
        JOIN lots l ON l.tenant_id=p.tenant_id AND l.warehouse_id=p.warehouse_id
        WHERE d.tenant_id=NEW.tenant_id AND d.id=NEW.delivery_id AND l.id=NEW.lot_id
    ) THEN
        RAISE EXCEPTION 'The courier lot must belong to the pickup warehouse';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_handover_check BEFORE INSERT ON pos_cod_handover_lines
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_manifest();
CREATE TRIGGER pos_cod_custody_check BEFORE INSERT ON pos_cod_custody
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_manifest();

CREATE FUNCTION require_pos_cod_handover() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pos_cod_handover_lines l
        WHERE l.tenant_id=NEW.tenant_id AND l.delivery_id=NEW.delivery_id
    ) THEN
        RAISE EXCEPTION 'A COD handover must include pickup lines';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER pos_cod_handover_required AFTER INSERT ON pos_cod_events
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.event_no=1 AND NEW.status='DISPATCHED')
    EXECUTE FUNCTION require_pos_cod_handover();

CREATE TRIGGER pos_cod_deliveries_history BEFORE UPDATE OR DELETE ON pos_cod_deliveries
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_events_history BEFORE UPDATE OR DELETE ON pos_cod_events
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_handover_history BEFORE UPDATE OR DELETE ON pos_cod_handover_lines
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_custody_history BEFORE UPDATE OR DELETE ON pos_cod_custody
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_deliveries_truncate BEFORE TRUNCATE ON pos_cod_deliveries
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_events_truncate BEFORE TRUNCATE ON pos_cod_events
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_handover_truncate BEFORE TRUNCATE ON pos_cod_handover_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_custody_truncate BEFORE TRUNCATE ON pos_cod_custody
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ settlement
-- The POS sale of a delivered pickup. cod_amount is its COD tender: what the customer still owes after the advance.
CREATE TABLE pos_cod_sales (
    tenant_id text NOT NULL,
    delivery_id text NOT NULL,
    sale_id text NOT NULL,
    cod_amount numeric(20,2) NOT NULL CHECK (cod_amount >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, delivery_id),
    UNIQUE (tenant_id, sale_id),
    FOREIGN KEY (tenant_id, delivery_id) REFERENCES pos_cod_deliveries(tenant_id, id),
    FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id)
);

CREATE FUNCTION check_pos_cod_sale() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pos_cod_events e
        WHERE e.tenant_id=NEW.tenant_id AND e.delivery_id=NEW.delivery_id AND e.status='DELIVERED'
          AND e.recorded_txid=txid_current()
    ) OR NOT EXISTS (
        SELECT 1 FROM pos_sale_tenders t
        WHERE t.tenant_id=NEW.tenant_id AND t.sale_id=NEW.sale_id
        HAVING COALESCE(SUM(t.amount) FILTER (WHERE t.type='COD'),0)=NEW.cod_amount
    ) THEN
        RAISE EXCEPTION 'Record the COD sale in the delivery confirmation transaction';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_sale_check BEFORE INSERT ON pos_cod_sales
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_sale();

-- What the courier collected from the customer: Dr COURIER_CUSTODY / Cr COD_RECEIVABLE on posting_date. Active
-- collections never exceed the sale's COD amount; the courier is the delivery's courier.
CREATE TABLE pos_cod_collections (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    number text NOT NULL,
    delivery_id text NOT NULL,
    courier_id text NOT NULL,
    amount numeric(20,2) NOT NULL CHECK (amount > 0),
    collected_at timestamp NOT NULL,
    posting_date date NOT NULL,
    reference text CHECK (length(btrim(reference)) BETWEEN 1 AND 120),
    entry_id text NOT NULL,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    FOREIGN KEY (tenant_id, delivery_id) REFERENCES pos_cod_sales(tenant_id, delivery_id),
    FOREIGN KEY (tenant_id, courier_id) REFERENCES pos_cod_couriers(tenant_id, id),
    FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX pos_cod_collections_courier ON pos_cod_collections (tenant_id, courier_id, created_at);
CREATE INDEX pos_cod_collections_delivery ON pos_cod_collections (tenant_id, delivery_id);

-- A collection entered by mistake, reversed before any remittance settled it (Dr COD_RECEIVABLE / Cr COURIER_CUSTODY).
CREATE TABLE pos_cod_collection_reversals (
    tenant_id text NOT NULL,
    collection_id text NOT NULL,
    reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 3 AND 400),
    posting_date date NOT NULL,
    entry_id text NOT NULL,
    reversed_by text NOT NULL,
    reversed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, collection_id),
    FOREIGN KEY (tenant_id, collection_id) REFERENCES pos_cod_collections(tenant_id, id),
    FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
    FOREIGN KEY (tenant_id, reversed_by) REFERENCES users(tenant_id, id)
);

CREATE FUNCTION check_pos_cod_collection() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    sold numeric;
    courier text;
BEGIN
    SELECT s.cod_amount,e.courier_id INTO sold,courier
    FROM pos_cod_sales s
    JOIN pos_cod_events e ON e.tenant_id=s.tenant_id AND e.delivery_id=s.delivery_id AND e.event_no=1
    WHERE s.tenant_id=NEW.tenant_id AND s.delivery_id=NEW.delivery_id
    FOR UPDATE OF s;
    IF NOT FOUND OR courier IS DISTINCT FROM NEW.courier_id OR NEW.amount + COALESCE((
        SELECT SUM(c.amount) FROM pos_cod_collections c
        WHERE c.tenant_id=NEW.tenant_id AND c.delivery_id=NEW.delivery_id
          AND NOT EXISTS (SELECT 1 FROM pos_cod_collection_reversals r
                          WHERE r.tenant_id=c.tenant_id AND r.collection_id=c.id)),0) > sold THEN
        RAISE EXCEPTION 'A COD collection cannot exceed what the customer owes the delivery courier';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_collection_check BEFORE INSERT ON pos_cod_collections
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_collection();

-- Courier cash handed over at a till: gross = the collections it settles, fee kept by the courier, received into the
-- drawer (a cash-in movement on COURIER_CUSTODY), variance = received - (gross - fee). A fee or variance needs the
-- COD_REMITTANCE supervisor approval and a reason (variance_reason). The reference is unique per courier.
CREATE TABLE pos_cod_remittances (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    number text NOT NULL,
    courier_id text NOT NULL,
    register_id text NOT NULL,
    session_id text NOT NULL,
    business_date date NOT NULL,
    reference text NOT NULL CHECK (length(btrim(reference)) BETWEEN 1 AND 100),
    gross numeric(20,2) NOT NULL CHECK (gross > 0),
    fee numeric(20,2) NOT NULL CHECK (fee >= 0 AND fee <= gross),
    received numeric(20,2) NOT NULL CHECK (received >= 0),
    variance numeric(20,2) NOT NULL,
    variance_reason text CHECK (variance_reason IS NULL OR length(btrim(variance_reason)) BETWEEN 3 AND 200),
    override_id text,
    cash_movement_id text,
    entry_id text NOT NULL,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    CHECK (variance = received - (gross - fee)),
    CHECK ((received > 0) = (cash_movement_id IS NOT NULL)),
    CHECK ((fee = 0 AND variance = 0) OR override_id IS NOT NULL),
    CHECK ((fee = 0 AND variance = 0) = (variance_reason IS NULL)),
    FOREIGN KEY (tenant_id, courier_id) REFERENCES pos_cod_couriers(tenant_id, id),
    FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
    FOREIGN KEY (tenant_id, session_id) REFERENCES pos_sessions(tenant_id, id),
    FOREIGN KEY (tenant_id, override_id) REFERENCES pos_overrides(tenant_id, id),
    FOREIGN KEY (tenant_id, cash_movement_id) REFERENCES pos_cash_movements(tenant_id, id),
    FOREIGN KEY (tenant_id, entry_id) REFERENCES journal_entries(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);
CREATE UNIQUE INDEX pos_cod_remittance_reference ON pos_cod_remittances (tenant_id, courier_id, lower(btrim(reference)));
CREATE INDEX pos_cod_remittances_date ON pos_cod_remittances (tenant_id, business_date, id);

CREATE TABLE pos_cod_remittance_lines (
    tenant_id text NOT NULL,
    remittance_id text NOT NULL,
    collection_id text NOT NULL,
    amount numeric(20,2) NOT NULL CHECK (amount > 0),
    PRIMARY KEY (tenant_id, remittance_id, collection_id),
    FOREIGN KEY (tenant_id, remittance_id) REFERENCES pos_cod_remittances(tenant_id, id),
    FOREIGN KEY (tenant_id, collection_id) REFERENCES pos_cod_collections(tenant_id, id)
);
CREATE INDEX pos_cod_remittance_lines_collection ON pos_cod_remittance_lines (tenant_id, collection_id);

-- A remittance settles only active collections of its own courier, never more than is still with the courier.
CREATE FUNCTION check_pos_cod_remittance_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    collected numeric;
BEGIN
    SELECT c.amount INTO collected
    FROM pos_cod_collections c JOIN pos_cod_remittances m ON m.tenant_id=c.tenant_id AND m.courier_id=c.courier_id
    WHERE c.tenant_id=NEW.tenant_id AND c.id=NEW.collection_id AND m.id=NEW.remittance_id
      AND NOT EXISTS (SELECT 1 FROM pos_cod_collection_reversals r
                      WHERE r.tenant_id=c.tenant_id AND r.collection_id=c.id)
    FOR UPDATE OF c;
    IF NOT FOUND OR NEW.amount + COALESCE((
        SELECT SUM(l.amount) FROM pos_cod_remittance_lines l
        WHERE l.tenant_id=NEW.tenant_id AND l.collection_id=NEW.collection_id),0) > collected THEN
        RAISE EXCEPTION 'A remittance can settle only cash its courier still holds';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_remittance_line_check BEFORE INSERT ON pos_cod_remittance_lines
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_remittance_line();

CREATE FUNCTION check_pos_cod_remittance_total() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.gross <> COALESCE((SELECT SUM(l.amount) FROM pos_cod_remittance_lines l
                              WHERE l.tenant_id=NEW.tenant_id AND l.remittance_id=NEW.id),0) THEN
        RAISE EXCEPTION 'A remittance must equal the collections it settles';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER pos_cod_remittance_total AFTER INSERT ON pos_cod_remittances
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_pos_cod_remittance_total();

-- A remitted collection is never reversed.
CREATE FUNCTION check_pos_cod_collection_reversal() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM pos_cod_collections c WHERE c.tenant_id=NEW.tenant_id AND c.id=NEW.collection_id FOR UPDATE;
    IF EXISTS (SELECT 1 FROM pos_cod_remittance_lines l
               WHERE l.tenant_id=NEW.tenant_id AND l.collection_id=NEW.collection_id) THEN
        RAISE EXCEPTION 'A collection settled by a remittance cannot be reversed';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER pos_cod_collection_reversal_check BEFORE INSERT ON pos_cod_collection_reversals
    FOR EACH ROW EXECUTE FUNCTION check_pos_cod_collection_reversal();

-- Damaged goods received back from a failed or refused delivery: the units moved from the courier's lot into a new
-- QUARANTINE lot (value-neutral) when the handback released the pickup.
CREATE TABLE pos_cod_quarantine (
    tenant_id text NOT NULL,
    delivery_id text NOT NULL,
    lot_id text NOT NULL,
    quarantine_lot_id text NOT NULL,
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (tenant_id, delivery_id, lot_id),
    FOREIGN KEY (tenant_id, delivery_id) REFERENCES pos_cod_deliveries(tenant_id, id),
    FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id),
    FOREIGN KEY (tenant_id, quarantine_lot_id) REFERENCES lots(tenant_id, id)
);

CREATE TRIGGER pos_cod_sales_history BEFORE UPDATE OR DELETE ON pos_cod_sales
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_collections_history BEFORE UPDATE OR DELETE ON pos_cod_collections
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_collection_reversals_history BEFORE UPDATE OR DELETE ON pos_cod_collection_reversals
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_remittances_history BEFORE UPDATE OR DELETE ON pos_cod_remittances
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_remittance_lines_history BEFORE UPDATE OR DELETE ON pos_cod_remittance_lines
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_quarantine_history BEFORE UPDATE OR DELETE ON pos_cod_quarantine
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_sales_truncate BEFORE TRUNCATE ON pos_cod_sales
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_collections_truncate BEFORE TRUNCATE ON pos_cod_collections
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_collection_reversals_truncate BEFORE TRUNCATE ON pos_cod_collection_reversals
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_remittances_truncate BEFORE TRUNCATE ON pos_cod_remittances
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_remittance_lines_truncate BEFORE TRUNCATE ON pos_cod_remittance_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cod_quarantine_truncate BEFORE TRUNCATE ON pos_cod_quarantine
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
