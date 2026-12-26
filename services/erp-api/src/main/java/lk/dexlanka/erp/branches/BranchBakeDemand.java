package lk.dexlanka.erp.branches;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.bakery.BakeDemand;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V132: the central bakery plans for its branches. On the bake plan of a branch's stock warehouse, the submitted daily
 * orders of the branches it supplies for that day count as orders, one row per ordering branch, and so do the cake
 * orders collected at those branches, which their own plans therefore leave out.
 */
@Component
class BranchBakeDemand implements BakeDemand {
    private final Store s;
    private final BranchDirectory directory;

    BranchBakeDemand(Store s, BranchDirectory directory) {
        this.s = s;
        this.directory = directory;
    }

    @Override
    public List<Demand> demand(String tenant, String warehouseId, LocalDate date) {
        var branch = stockedAt(tenant, warehouseId);
        if (branch == null) return List.of();
        var out = new ArrayList<Demand>();
        for (var r : s.list("""
                SELECT l.item_id,b.name AS branch_name,SUM(l.quantity) AS quantity
                FROM branch_orders o
                JOIN branch_order_lines l ON l.tenant_id=o.tenant_id AND in_company(l.company_id) AND l.order_id=o.id
                JOIN branches b ON b.tenant_id=o.tenant_id AND in_company(b.company_id) AND b.id=o.branch_id
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.supplier_branch_id=? AND o.delivery_date=?
                  AND o.status='SUBMITTED'
                GROUP BY l.item_id,b.name ORDER BY b.name""", tenant, branch.get("id"), date))
            out.add(new Demand(str(r, "item_id"), str(r, "branch_name") + " order", dec(r.get("quantity"))));
        return out;
    }

    @Override
    public List<CakePickups> suppliedCakePickups(String tenant, String warehouseId) {
        var branch = stockedAt(tenant, warehouseId);
        if (branch == null) return List.of();
        return directory.list(tenant).stream()
                .filter(b -> branch.get("id").equals(b.get("supplied_by")))
                .map(b -> new CakePickups(str(b, "name") + " cake orders", directory.warehouses(tenant, b)))
                .toList();
    }

    @Override
    public boolean cakesBakedElsewhere(String tenant, String warehouseId) {
        var branch = directory.ofWarehouse(tenant, warehouseId);
        if (branch == null) return false;
        var supplier = directory.byId(tenant, (String) branch.get("supplied_by"));
        return directory.stockWarehouse(tenant, supplier) != null;
    }

    /** The branch whose stock warehouse this is, or null. */
    private Map<String, Object> stockedAt(String tenant, String warehouseId) {
        var branch = directory.ofWarehouse(tenant, warehouseId);
        return branch != null && warehouseId.equals(directory.stockWarehouse(tenant, branch)) ? branch : null;
    }
}
