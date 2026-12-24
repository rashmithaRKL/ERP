package lk.dexlanka.erp.catalog;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} keys owned by the catalog: organization, plant, partners, work centers, items and BOMs. (The
 * {@code users} key was removed in V9; administrators read {@code GET /api/admin/users}.)
 */
@Component
class CatalogStateSections implements StateContributor {
    /** BOM lines are capped higher than the other lists: several lines per revision. */
    static final int BOM_LINES_CAP = 1000;

    private final Store s;

    CatalogStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("company", 100, this::company),
                StateSection.of("factories", 120, this::factories),
                StateSection.of("warehouses", 130, this::warehouses),
                StateSection.capped("partners", 140, StateSection.CAP, this::partners),
                StateSection.of("machines", 150, this::machines),
                StateSection.capped("items", 160, StateSection.CAP, this::items),
                StateSection.capped("boms", 180, StateSection.CAP, this::boms),
                StateSection.capped("bomLines", 190, BOM_LINES_CAP, this::bomLines));
    }

    /**
     * The workspace header. MB-28a: {@code name} is the session company's name in a second company (the workspace name in
     * the primary company, as before), with {@code company_id} and {@code company_code} added.
     */
    private Map<String, Object> company(StateRequest r) {
        return s.one("""
                SELECT t.id,CASE WHEN c.id=t.id THEN t.name ELSE c.name END AS name,t.currency,t.demo,
                       c.id AS company_id,c.code AS company_code
                FROM tenants t JOIN companies c ON c.tenant_id=t.id AND c.id=?
                WHERE t.id=?""", Store.company(r.actor()), r.tenant());
    }

    private List<Map<String, Object>> factories(StateRequest r) {
        return s.list("SELECT * FROM factories WHERE tenant_id=? ORDER BY id", r.tenant());
    }

    private List<Map<String, Object>> warehouses(StateRequest r) {
        return s.list("SELECT * FROM warehouses WHERE tenant_id=? ORDER BY name", r.tenant());
    }

    private List<Map<String, Object>> partners(StateRequest r, int limit) {
        return s.list("SELECT * FROM partners WHERE tenant_id=? ORDER BY name,id LIMIT ?", r.tenant(), limit);
    }

    private List<Map<String, Object>> machines(StateRequest r) {
        return s.list("""
                SELECT m.*,
                       COALESCE((SELECT SUM(o.good_qty) FROM manufacturing_orders o
                                 WHERE o.tenant_id=m.tenant_id AND in_company(o.company_id) AND o.machine_id=m.id),0) AS output
                FROM machines m
                WHERE m.tenant_id=?
                ORDER BY code""", r.tenant());
    }

    private List<Map<String, Object>> items(StateRequest r, int limit) {
        return ItemQuery.withoutLifecycleDetail(s.list("""
                SELECT i.*,st.on_hand,st.reserved,st.available,st.stock_value
                FROM (SELECT * FROM items WHERE tenant_id=? ORDER BY sku LIMIT ?) i
                """ + ItemQuery.STOCK + " ORDER BY i.sku", r.tenant(), limit));
    }

    private List<Map<String, Object>> boms(StateRequest r, int limit) {
        return s.list("""
                SELECT b.*,i.name AS product,i.sku,
                       (SELECT name FROM users u WHERE u.tenant_id=b.tenant_id AND u.id=b.created_by) AS created_by_name,
                       (SELECT name FROM users u WHERE u.tenant_id=b.tenant_id AND u.id=b.approved_by) AS approved_by_name,
                       (SELECT COALESCE(SUM(bl.quantity*mi.standard_cost),0)
                        FROM bom_lines bl
                        JOIN items mi ON mi.tenant_id=bl.tenant_id AND mi.id=bl.item_id
                        WHERE bl.tenant_id=b.tenant_id AND bl.bom_id=b.id)/b.output_qty/b.yield_factor AS unit_cost
                FROM boms b
                JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.product_id
                WHERE b.tenant_id=?
                ORDER BY i.name,b.revision DESC
                LIMIT ?""", r.tenant(), limit);
    }

    private List<Map<String, Object>> bomLines(StateRequest r, int limit) {
        return s.list("""
                SELECT l.*,i.name,i.sku,i.uom,i.standard_cost
                FROM bom_lines l
                JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=?
                ORDER BY l.bom_id,i.name
                LIMIT ?""", r.tenant(), limit);
    }
}
