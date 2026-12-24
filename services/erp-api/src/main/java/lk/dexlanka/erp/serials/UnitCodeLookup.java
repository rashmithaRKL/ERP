package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * V122: the till's scan of a unit's own code. A code that no product barcode matches is looked up among the serial
 * units; a unit that can be sold here comes back with its product, any other answers why not (409): already sold (with
 * the date, and the receipt for those who see it), returned and awaiting a check, at another location, on hold.
 */
@Component
public class UnitCodeLookup {
    /** The product and serial of the scanned unit. */
    public record Unit(String itemId, String serial) {}

    private final Store s;
    private final SerialQuery query;

    UnitCodeLookup(Store s, SerialQuery query) {
        this.s = s;
        this.query = query;
    }

    /**
     * The unit with this code that the register at {@code warehouseId} can sell, null when no unit has this code; 409
     * with the reason when the unit cannot be sold here.
     */
    public Unit resolve(Actor a, String code, String warehouseId) {
        String serial = SerialFormat.normalize(code);
        if (serial.isEmpty()) return null;
        var rows = s.list("""
                SELECT u.id,u.item_id,u.serial_no,u.status,u.warehouse_id,i.sku,i.name
                FROM serial_units u JOIN items i ON i.tenant_id=u.tenant_id AND i.id=u.item_id
                WHERE u.tenant_id=? AND u.serial_no=?
                ORDER BY (u.status='IN_STOCK') DESC,(u.warehouse_id IS NOT DISTINCT FROM ?) DESC,i.sku""", a.tenant(), serial, warehouseId);
        if (rows.isEmpty()) return null;
        var unit = rows.getFirst();
        // V112 keeps a serial unique per product only: the same code on two products is ambiguous unless exactly one of
        // them is in stock here.
        if (rows.size() > 1) {
            var here = rows.stream()
                    .filter(r -> "IN_STOCK".equals(r.get("status"))
                            && str(r, "warehouse_id").equals(warehouseId))
                    .toList();
            if (here.size() != 1) {
                var skus = new ArrayList<String>();
                for (var r : rows) skus.add(str(r, "sku"));
                throw conflict("Code " + serial + " is on more than one product (SKU " + String.join(", SKU ", skus)
                        + "). Find the product by name and scan the code in its serial list.");
            }
            unit = here.getFirst();
        }
        String what = unit.get("name") + " (code " + serial + ")";
        String status = str(unit, "status");
        switch (status) {
            case "IN_STOCK" -> {
                var check = query.check(a, str(unit, "item_id"), serial, warehouseId);
                if (!Boolean.TRUE.equals(check.get("sellable")))
                    throw conflict(what + " cannot be sold here: " + check.get("reason"));
                return new Unit(str(unit, "item_id"), serial);
            }
            case "SOLD" -> throw conflict(sold(a, what, str(unit, "id")));
            case "RETURNED" ->
                throw conflict(
                        what
                                + " was returned and is waiting to be checked. Put it back in stock in Products before selling it.");
            case "RESERVED" -> throw conflict(what + " is reserved for a stock transfer.");
            case "DEFECTIVE" -> throw conflict(what + " is marked defective.");
            default -> throw conflict(what + " was scrapped.");
        }
    }

    private String sold(Actor a, String what, String unitId) {
        var sale = s.list("""
                SELECT ss.sold_on,ps.number,ps.cashier_id FROM serial_sales ss
                JOIN pos_sales ps ON ps.tenant_id=ss.tenant_id AND ps.id=ss.pos_sale_id
                WHERE ss.tenant_id=? AND ss.unit_id=? AND ss.ended_at IS NULL""", a.tenant(), unitId);
        if (sale.isEmpty()) return "Already sold: " + what + ".";
        Map<String, Object> row = sale.getFirst();
        return "Already sold: " + what + " was sold on " + row.get("sold_on")
                + (SerialQuery.sees(a, row.get("cashier_id")) ? ", receipt " + row.get("number") : "") + ".";
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
