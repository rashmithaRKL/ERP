-- V30 operations analytics reads delivery postings and inspection decisions over tenant-scoped time windows.
CREATE INDEX deliveries_tenant_created ON deliveries(tenant_id, created_at);
CREATE INDEX inspections_tenant_decided ON inspections(tenant_id, inspected_at) WHERE inspected_at IS NOT NULL;
