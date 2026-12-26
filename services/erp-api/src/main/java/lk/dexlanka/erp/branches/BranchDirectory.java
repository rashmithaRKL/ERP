package lk.dexlanka.erp.branches;

import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;

/**
 * V132 branch facts for other packages (the till's offline pack, the shop server, the bake plan and the business
 * overview): a branch of the session company by id or by one of its warehouses, and where its stock is. Reads only,
 * inside the caller's transaction.
 */
@Service
public class BranchDirectory {
    static final String COLUMNS = """
            b.id,b.code,b.name,b.kind,b.address,b.phone,b.opening_hours::text AS opening_hours,b.receipt_prefix,
            b.site_id,b.stock_warehouse_id,b.transit_warehouse_id,b.supplied_by,b.is_default,b.active,b.company_id""";

    private final Store s;
    private final ObjectMapper json;

    BranchDirectory(Store s, ObjectMapper json) {
        this.s = s;
        this.json = json;
    }

    /** The rows with {@code opening_hours} as an object instead of its JSON text. */
    List<Map<String, Object>> hours(List<Map<String, Object>> rows) {
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows) out.add(hours(r));
        return out;
    }

    Map<String, Object> hours(Map<String, Object> row) {
        Object text = row.get("opening_hours");
        if (!(text instanceof String value)) return row;
        var copy = new LinkedHashMap<String, Object>(row);
        try {
            copy.put("opening_hours", json.readValue(value, new TypeReference<Map<String, Object>>() {}));
        } catch (Exception e) {
            copy.put("opening_hours", Map.of());
        }
        return copy;
    }

    /** The branches of the session company, the default first, then by code. */
    public List<Map<String, Object>> list(String tenant) {
        return hours(s.list(
                "SELECT " + COLUMNS
                        + " FROM branches b WHERE b.tenant_id=? AND in_company(b.company_id) ORDER BY b.is_default DESC,b.code",
                tenant));
    }

    /** How many active branches the session company has (the pages show branch pickers from two on). */
    public int count(String tenant) {
        return ((Number) s.one(
                                "SELECT COUNT(*) AS n FROM branches b WHERE b.tenant_id=? AND in_company(b.company_id) AND b.active",
                                tenant)
                        .get("n"))
                .intValue();
    }

    /** The branch, or null. */
    public Map<String, Object> byId(String tenant, String id) {
        if (id == null || id.isBlank()) return null;
        var rows = s.list(
                "SELECT " + COLUMNS + " FROM branches b WHERE b.tenant_id=? AND in_company(b.company_id) AND b.id=?",
                tenant,
                id);
        return rows.isEmpty() ? null : hours(rows.getFirst());
    }

    /** The branch whose site the warehouse is at, or null. */
    public Map<String, Object> ofWarehouse(String tenant, String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) return null;
        var rows = s.list("SELECT " + COLUMNS + """
                 FROM branches b JOIN warehouses w ON w.tenant_id=b.tenant_id AND w.factory_id=b.site_id
                WHERE b.tenant_id=? AND in_company(b.company_id) AND w.id=?""", tenant, warehouseId);
        return rows.isEmpty() ? null : hours(rows.getFirst());
    }

    /**
     * Where the branch's stock is: its stock warehouse, else the warehouse of its first active till, else the first
     * active finished goods warehouse at its site, else any active warehouse there (null when the site has none).
     */
    public String stockWarehouse(String tenant, Map<String, Object> branch) {
        if (branch == null) return null;
        if (branch.get("stock_warehouse_id") != null) return str(branch, "stock_warehouse_id");
        var rows = s.list("""
                SELECT w.id FROM warehouses w
                WHERE w.tenant_id=? AND w.factory_id=? AND w.active
                ORDER BY EXISTS (SELECT 1 FROM pos_registers r WHERE r.tenant_id=w.tenant_id AND r.warehouse_id=w.id AND r.active) DESC,
                         (w.kind='FINISHED') DESC,w.id LIMIT 1""", tenant, branch.get("site_id"));
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    /** The warehouses at the branch's site (its stock, store rooms and in-transit warehouse). */
    public List<String> warehouses(String tenant, Map<String, Object> branch) {
        return s
                .list(
                        "SELECT id FROM warehouses WHERE tenant_id=? AND factory_id=? ORDER BY id",
                        tenant,
                        branch.get("site_id"))
                .stream()
                .map(r -> str(r, "id"))
                .toList();
    }

    /** What a shop server shows of the branch at its site, or null. */
    public Map<String, Object> briefOfSite(String tenant, String siteId) {
        var rows = s.list(
                "SELECT " + COLUMNS
                        + " FROM branches b WHERE b.tenant_id=? AND in_company(b.company_id) AND b.site_id=?",
                tenant,
                siteId);
        return rows.isEmpty() ? null : brief(hours(rows.getFirst()));
    }

    /** What a till or shop server shows of its branch (name, address, hours, receipt prefix), or null. */
    public Map<String, Object> brief(String tenant, String warehouseId) {
        var b = ofWarehouse(tenant, warehouseId);
        return b == null ? null : brief(b);
    }

    private static Map<String, Object> brief(Map<String, Object> b) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", b.get("id"));
        out.put("code", b.get("code"));
        out.put("name", b.get("name"));
        out.put("kind", b.get("kind"));
        out.put("address", b.get("address"));
        out.put("phone", b.get("phone"));
        out.put("opening_hours", b.get("opening_hours"));
        out.put("receipt_prefix", b.get("receipt_prefix"));
        return out;
    }
}
