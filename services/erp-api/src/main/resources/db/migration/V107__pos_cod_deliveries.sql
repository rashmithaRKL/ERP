-- COD operational records only. Never infer payment, revenue or a till movement from a handover.
-- A delivery owns the open remainder of a V89 pickup. Register, warehouse and customer come
-- from that pickup, not from client-supplied delivery fields.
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
-- releases custody. A full handback or pre-dispatch cancellation restores pickup ownership.
CREATE TABLE pos_cod_events (
    tenant_id text NOT NULL,
    delivery_id text NOT NULL,
    event_no integer NOT NULL CHECK (event_no > 0),
    status text NOT NULL CHECK (status IN ('DISPATCHED', 'FAILED', 'REFUSED', 'CANCELLED', 'RETURNED')),
    courier_id text,
    tracking text CHECK (length(btrim(tracking)) BETWEEN 1 AND 120),
    reason text CHECK (length(btrim(reason)) BETWEEN 3 AND 400),
    occurred_at timestamp NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT now(),
    recorded_by text NOT NULL,
    recorded_txid bigint NOT NULL,
    PRIMARY KEY (tenant_id, delivery_id, event_no),
    CHECK ((event_no = 1 AND status='DISPATCHED') = (courier_id IS NOT NULL)),
    CHECK ((event_no = 1 AND status='DISPATCHED') = (tracking IS NOT NULL)),
    CHECK ((status = 'DISPATCHED') = (reason IS NULL)),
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
           WHEN 'DISPATCHED' THEN NEW.status IN ('FAILED','REFUSED')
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
    FOR EACH ROW WHEN (NEW.status IN ('CANCELLED','RETURNED'))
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
