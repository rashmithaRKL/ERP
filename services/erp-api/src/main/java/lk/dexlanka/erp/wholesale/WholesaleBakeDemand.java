package lk.dexlanka.erp.wholesale;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lk.dexlanka.erp.bakery.BakeDemand;
import lk.dexlanka.erp.branches.BranchDirectory;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V132: wholesale demand on the bake plan of the supplying branch's stock warehouse: the open and held wholesale orders
 * delivering that day, and the standing orders that deliver that day and have no order for it yet (the 14:00 job makes
 * them), so tomorrow's plan shows the café's buns before the order exists.
 */
@Component
class WholesaleBakeDemand implements BakeDemand {
    private final Store s;
    private final BranchDirectory directory;

    WholesaleBakeDemand(Store s, BranchDirectory directory) {
        this.s = s;
        this.directory = directory;
    }

    @Override
    public List<Demand> demand(String tenant, String warehouseId, LocalDate date) {
        var branch = directory.ofWarehouse(tenant, warehouseId);
        if (branch == null || !warehouseId.equals(directory.stockWarehouse(tenant, branch))) return List.of();
        var out = new ArrayList<Demand>();
        for (var r : s.list("""
                SELECT l.product_id AS item_id,SUM(l.base_quantity-l.delivered) AS quantity
                FROM wholesale_orders o
                JOIN sales_order_lines l ON l.tenant_id=o.tenant_id AND in_company(l.company_id) AND l.sales_order_id=o.sales_order_id
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.branch_id=? AND o.delivery_date=?
                  AND o.status IN ('HELD','OPEN')
                GROUP BY l.product_id""", tenant, branch.get("id"), date))
            out.add(new Demand(str(r, "item_id"), "Wholesale orders", dec(r.get("quantity"))));
        for (var r : s.list("""
                SELECT l.item_id,SUM(l.quantity) AS quantity
                FROM standing_orders x
                JOIN standing_order_lines l ON l.tenant_id=x.tenant_id AND in_company(l.company_id) AND l.standing_order_id=x.id
                JOIN wholesale_customers w ON w.tenant_id=x.tenant_id AND in_company(w.company_id) AND w.customer_id=x.customer_id
                WHERE x.tenant_id=? AND in_company(x.company_id) AND x.active AND w.active AND w.branch_id=?
                  AND ?=ANY(x.weekdays) AND x.start_date<=? AND (x.end_date IS NULL OR x.end_date>=?)
                  AND NOT EXISTS (SELECT 1 FROM wholesale_orders o WHERE o.tenant_id=x.tenant_id AND in_company(o.company_id)
                                  AND o.standing_order_id=x.id AND o.delivery_date=?)
                GROUP BY l.item_id""", tenant, branch.get("id"), date.getDayOfWeek().getValue(), date, date, date))
            out.add(new Demand(str(r, "item_id"), "Standing orders", dec(r.get("quantity"))));
        return out;
    }
}
