package lk.dexlanka.erp.platform;

import org.springframework.stereotype.Component;

/**
 * The one path that creates a workspace (tenant) and its standard seed data, shared by the demo seed, the first-start
 * bootstrap ({@code demo.DemoSeed}) and V42 provisioning ({@code operator.ProvisioningService}). Inserting the tenant
 * row fires the per-tenant seed triggers (units of measure V4, defect codes V12, chart of accounts V24, period-close
 * checklist V28); this class adds the plant and its RAW and FINISHED warehouses that every command expects. Call it
 * inside the caller's transaction.
 */
@Component
public class TenantSetup {
    private final Store s;

    public TenantSetup(Store s) {
        this.s = s;
    }

    /** Ids derived from the tenant id: {@code <tenant>-plant}, {@code <tenant>-raw}, {@code <tenant>-finished}. */
    public record Workspace(String tenant, String plant, String rawWarehouse, String finishedWarehouse) {}

    /**
     * MB-1c: runs under the new workspace's row-level security context, which the seed triggers' inserts need; the
     * caller sets it again for anything it adds afterwards.
     */
    public Workspace create(
            String tenant, String name, boolean demo, String currency, String plantName, String plantLocation) {
        return TenantContext.call(tenant, () -> insert(tenant, name, demo, currency, plantName, plantLocation));
    }

    private Workspace insert(
            String tenant, String name, boolean demo, String currency, String plantName, String plantLocation) {
        s.db().update("INSERT INTO tenants(id,name,demo,currency) VALUES(?,?,?,?)", tenant, name, demo, currency);
        var w = new Workspace(tenant, tenant + "-plant", tenant + "-raw", tenant + "-finished");
        s.db().update(
                        "INSERT INTO factories(id,tenant_id,name,location) VALUES(?,?,?,?)",
                        w.plant(),
                        tenant,
                        plantName,
                        plantLocation);
        s.db().update(
                        "INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES(?,?,?,?,?)",
                        w.rawWarehouse(),
                        tenant,
                        w.plant(),
                        "Raw material warehouse",
                        "RAW");
        s.db().update(
                        "INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES(?,?,?,?,?)",
                        w.finishedWarehouse(),
                        tenant,
                        w.plant(),
                        "Finished goods warehouse",
                        "FINISHED");
        return w;
    }
}
