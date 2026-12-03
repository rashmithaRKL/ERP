package lk.dexlanka.erp.sites;

import static lk.dexlanka.erp.platform.Store.str;

import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;

/** Site metadata uses the same stable factory IDs as stock, work centers and signed licences. */
@Service
public class SiteDirectory {
    private final Store s;

    SiteDirectory(Store s) {
        this.s = s;
    }

    /** Operational plant selection matches warehouse creation and the first factory in the workspace snapshot. */
    public String primarySiteId(String tenant) {
        return str(s.one("SELECT id FROM factories WHERE tenant_id=? ORDER BY id LIMIT 1", tenant), "id");
    }

    /** Called inside an authorized tenant command transaction. */
    public Map<String, Object> updateMetadata(String tenant, String id, String name, String location) {
        return s.one(
                "UPDATE factories SET name=?,location=? WHERE tenant_id=? AND id=? RETURNING id,name,location",
                name,
                location,
                tenant,
                id);
    }

    Map<String, Object> metadata(String tenant, int limit) {
        return Map.of(
                "sites",
                s.list(
                        "SELECT id,name,location FROM factories WHERE tenant_id=? ORDER BY name,id LIMIT ?",
                        tenant,
                        limit),
                "warehouses",
                s.list(
                        "SELECT id,factory_id AS \"siteId\",name,active FROM warehouses WHERE tenant_id=? ORDER BY name,id LIMIT ?",
                        tenant,
                        limit));
    }
}
