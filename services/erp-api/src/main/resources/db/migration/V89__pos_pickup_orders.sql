CREATE TABLE pos_pickup_orders (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    number text NOT NULL,
    register_id text NOT NULL,
    warehouse_id text NOT NULL,
    customer_id text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('CAKE', 'RESERVATION')),
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'COLLECTED', 'CANCELLED')),
    pickup_at timestamp NOT NULL,
    instructions text NOT NULL DEFAULT '',
    cart jsonb NOT NULL,
    quoted_total numeric(20,2) NOT NULL CHECK (quoted_total > 0),
    advance_amount numeric(20,2) NOT NULL DEFAULT 0 CHECK (advance_amount BETWEEN 0 AND quoted_total),
    advance_receipt_id text,
    sale_id text,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    closed_by text,
    closed_at timestamptz,
    cancellation_reason text,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, number),
    UNIQUE (tenant_id, advance_receipt_id),
    UNIQUE (tenant_id, sale_id),
    CHECK ((advance_amount > 0) = (advance_receipt_id IS NOT NULL)),
    CHECK ((status = 'COLLECTED') = (sale_id IS NOT NULL)),
    CHECK ((status = 'OPEN') = (closed_at IS NULL)),
    CHECK ((status = 'OPEN') = (closed_by IS NULL)),
    CHECK ((status = 'CANCELLED') = (cancellation_reason IS NOT NULL)),
    FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES partners(tenant_id, id),
    FOREIGN KEY (tenant_id, advance_receipt_id) REFERENCES customer_receipts(tenant_id, id),
    FOREIGN KEY (tenant_id, sale_id) REFERENCES pos_sales(tenant_id, id),
    FOREIGN KEY (tenant_id, created_by) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, closed_by) REFERENCES users(tenant_id, id)
);

CREATE INDEX pos_pickup_orders_register_due
    ON pos_pickup_orders (tenant_id, register_id, status, pickup_at, id);

CREATE TABLE pos_pickup_lots (
    tenant_id text NOT NULL,
    pickup_id text NOT NULL,
    lot_id text NOT NULL,
    quantity numeric(20,6) NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (tenant_id, pickup_id, lot_id),
    FOREIGN KEY (tenant_id, pickup_id) REFERENCES pos_pickup_orders(tenant_id, id),
    FOREIGN KEY (tenant_id, lot_id) REFERENCES lots(tenant_id, id)
);
