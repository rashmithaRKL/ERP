ALTER TABLE pos_pickup_orders
    ADD COLUMN customer_reference varchar(120),
    ADD COLUMN cake_details jsonb,
    ADD COLUMN production_at timestamp,
    ADD COLUMN maker_id text,
    ADD COLUMN cake_stage text,
    ADD COLUMN version integer NOT NULL DEFAULT 0 CHECK (version >= 0),
    ADD CONSTRAINT pos_pickup_maker_fk FOREIGN KEY (tenant_id, maker_id) REFERENCES users(tenant_id, id),
    ADD CONSTRAINT pos_pickup_cake_stage CHECK (cake_stage IN ('AWAITING_PRODUCTION', 'IN_PRODUCTION', 'READY')),
    ADD CONSTRAINT pos_pickup_cake_fields CHECK (
        kind = 'CAKE' OR
        (cake_details IS NULL AND production_at IS NULL AND maker_id IS NULL AND cake_stage IS NULL)
    ),
    ADD CONSTRAINT pos_pickup_production_time CHECK (production_at <= pickup_at);

CREATE INDEX pos_pickup_production_schedule
    ON pos_pickup_orders (tenant_id, (COALESCE(production_at, pickup_at)), id)
    WHERE kind = 'CAKE';

-- V89's unnamed checks enforce its original status choices and require a human closer.
-- Locate the exact checks by their referenced columns, including their generated names.
DO $$
DECLARE
    old_check record;
    checks_replaced integer := 0;
BEGIN
    FOR old_check IN
        SELECT c.conname
        FROM pg_constraint c
        WHERE c.conrelid = 'pos_pickup_orders'::regclass AND c.contype = 'c'
          AND (SELECT array_agg(a.attname::text ORDER BY a.attname::text)
               FROM pg_attribute a
               WHERE a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey))
              IN (ARRAY['status'], ARRAY['closed_by', 'status'])
    LOOP
        EXECUTE format('ALTER TABLE pos_pickup_orders DROP CONSTRAINT %I', old_check.conname);
        checks_replaced := checks_replaced + 1;
    END LOOP;
    IF checks_replaced <> 2 THEN
        RAISE EXCEPTION 'Expected two V89 pickup status checks, found %', checks_replaced;
    END IF;
END;
$$;

ALTER TABLE pos_pickup_orders
    ADD COLUMN expires_at timestamp,
    ADD COLUMN cod_delivery_id text,
    ADD CONSTRAINT pos_pickup_cod_open CHECK (cod_delivery_id IS NULL OR status = 'OPEN'),
    ADD CONSTRAINT pos_pickup_expiry_time CHECK (
        expires_at IS NULL OR (kind = 'RESERVATION' AND expires_at >= pickup_at)
    ),
    ADD CONSTRAINT pos_pickup_status CHECK (status IN ('OPEN', 'COLLECTED', 'CANCELLED', 'EXPIRED')),
    ADD CONSTRAINT pos_pickup_closed_by CHECK ((status IN ('OPEN', 'EXPIRED')) = (closed_by IS NULL)),
    ADD CONSTRAINT pos_pickup_expired_requires_deadline CHECK (status <> 'EXPIRED' OR expires_at IS NOT NULL);

CREATE INDEX pos_pickup_expiry_due
    ON pos_pickup_orders (expires_at, tenant_id, id)
    WHERE status = 'OPEN' AND expires_at IS NOT NULL;

-- Partial collection: one row per saved cart line (line_no = its 1-based position), and one row per collection sale.
CREATE TABLE pos_pickup_lines (
    tenant_id text NOT NULL,
    pickup_id text NOT NULL,
    line_no integer NOT NULL CHECK (line_no > 0),
    kind text NOT NULL CHECK (kind IN ('ITEM', 'CHARGE')),
    item_id text,
    charge_code text,
    unit text,
    booked_quantity numeric(20,6) NOT NULL CHECK (booked_quantity > 0),
    collected_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (collected_quantity >= 0),
    released_quantity numeric(20,6) NOT NULL DEFAULT 0 CHECK (released_quantity >= 0),
    booked_amount numeric(20,2) CHECK (booked_amount >= 0),
    PRIMARY KEY (tenant_id, pickup_id, line_no),
    FOREIGN KEY (tenant_id, pickup_id) REFERENCES pos_pickup_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items(tenant_id, id),
    CHECK ((kind = 'ITEM') = (item_id IS NOT NULL AND charge_code IS NULL)),
    CHECK ((kind = 'CHARGE') = (charge_code IS NOT NULL AND item_id IS NULL)),
    CHECK (collected_quantity + released_quantity <= booked_quantity)
);

CREATE TABLE pos_pickup_collections (
    id text PRIMARY KEY,
    tenant_id text NOT NULL,
    pickup_id text NOT NULL,
    sale_id text NOT NULL,
    seq integer NOT NULL CHECK (seq > 0),
    final boolean NOT NULL,
    lines jsonb NOT NULL,
    booked_value numeric(20,2) NOT NULL CHECK (booked_value >= 0),
    advance_applied numeric(20,2) NOT NULL DEFAULT 0 CHECK (advance_applied >= 0),
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, sale_id),
    UNIQUE (tenant_id, pickup_id, seq),
    FOREIGN KEY (tenant_id, pickup_id) REFERENCES pos_pickup_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id)
);

-- Existing bookings: lines from the saved cart, settled by the booking's status; collected bookings get their sale as
-- the one final collection, with the advance their checkout applied (the lesser of the advance and the sale total).
INSERT INTO pos_pickup_lines(tenant_id,pickup_id,line_no,kind,item_id,charge_code,unit,booked_quantity,
                             collected_quantity,released_quantity,booked_amount)
SELECT p.tenant_id, p.id, l.no::integer,
       CASE WHEN NULLIF(btrim(l.line->>'itemId'), '') IS NOT NULL THEN 'ITEM' ELSE 'CHARGE' END,
       NULLIF(btrim(l.line->>'itemId'), ''),
       CASE WHEN NULLIF(btrim(l.line->>'itemId'), '') IS NULL THEN l.line->>'chargeCode' END,
       NULLIF(btrim(l.line->>'unit'), ''),
       (l.line->>'quantity')::numeric,
       CASE WHEN p.status = 'COLLECTED' THEN (l.line->>'quantity')::numeric ELSE 0 END,
       CASE WHEN p.status IN ('CANCELLED', 'EXPIRED') THEN (l.line->>'quantity')::numeric ELSE 0 END,
       CASE WHEN jsonb_array_length(p.cart->'lines') = 1 THEN p.quoted_total END
FROM pos_pickup_orders p
CROSS JOIN LATERAL jsonb_array_elements(p.cart->'lines') WITH ORDINALITY AS l(line, no);

INSERT INTO pos_pickup_collections(id,tenant_id,pickup_id,sale_id,seq,final,lines,booked_value,advance_applied,
                                   created_by,created_at)
SELECT 'v115-' || p.id, p.tenant_id, p.id, p.sale_id, 1, true,
       (SELECT COALESCE(jsonb_agg(jsonb_build_object('line_id', pl.line_no, 'quantity', trim_scale(pl.booked_quantity))
                                  ORDER BY pl.line_no), '[]'::jsonb)
        FROM pos_pickup_lines pl WHERE pl.tenant_id = p.tenant_id AND pl.pickup_id = p.id),
       p.quoted_total, LEAST(p.advance_amount, s.total_amount), p.closed_by, COALESCE(p.closed_at, s.completed_at)
FROM pos_pickup_orders p
JOIN pos_sales s ON s.tenant_id = p.tenant_id AND s.id = p.sale_id
WHERE p.status = 'COLLECTED';

CREATE INDEX pos_pickup_collections_pickup ON pos_pickup_collections (tenant_id, pickup_id, seq);

-- A collection is posted history, like the sale it links: append-only.
CREATE TRIGGER pos_pickup_collections_immutable BEFORE UPDATE OR DELETE ON pos_pickup_collections
    FOR EACH ROW EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_pickup_collections_truncate_guard BEFORE TRUNCATE ON pos_pickup_collections
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
