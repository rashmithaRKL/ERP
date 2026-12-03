-- Tenants are companies and existing factory IDs are site IDs, including for V36 licences.
-- Warehouse membership already has a tenant-safe factory FK. Existing users keep full warehouse access.
ALTER TABLE users
    ADD COLUMN warehouse_scoped boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT users_admin_unrestricted CHECK (role <> 'ADMIN' OR NOT warehouse_scoped);

CREATE TABLE user_site_grants (
    tenant_id text NOT NULL,
    user_id text NOT NULL,
    site_id text NOT NULL,
    PRIMARY KEY (tenant_id, user_id, site_id),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, site_id) REFERENCES factories(tenant_id, id)
);

CREATE TABLE user_warehouse_grants (
    tenant_id text NOT NULL,
    user_id text NOT NULL,
    warehouse_id text NOT NULL,
    PRIMARY KEY (tenant_id, user_id, warehouse_id),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses(tenant_id, id)
);

CREATE INDEX user_site_grants_site ON user_site_grants(tenant_id, site_id);
CREATE INDEX user_warehouse_grants_warehouse ON user_warehouse_grants(tenant_id, warehouse_id);
CREATE INDEX warehouses_site ON warehouses(tenant_id, factory_id, id);
