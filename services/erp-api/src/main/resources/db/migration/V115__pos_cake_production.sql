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
