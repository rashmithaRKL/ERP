package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V112 (MB-6b): the narrow calls existing flows make so serial units follow the stock. Each runs inside the caller's
 * command transaction (after the caller has locked the tenant) and does nothing for documents without serial-tracked
 * items, so untracked sales, returns and transfers behave exactly as before.
 *
 * <ul>
 *   <li>{@link #posSaleCompleted}: {@code PosSaleService.complete}, after the receipt lines are written.
 *   <li>{@link #posReturnPosted}: {@code PosReturnService.create}, after the return is posted.
 *   <li>{@link #posSaleVoided}: {@code PosReturnService.postVoid}, after the reversing return is posted.
 *   <li>{@link #transferPosted} / {@link #transferCancelled}: {@code TransferService.post} (after the destination
 *       lots exist) and {@code TransferService.cancel}.
 * </ul>
 */
@Component
public class SerialHooks {
    private final Store s;
    private final SerialUnits units;
    private final SerialService service;

    SerialHooks(Store s, SerialUnits units, SerialService service) {
        this.s = s;
        this.units = units;
        this.service = service;
    }

    // ------------------------------------------------------------------ point of sale

    /**
     * Marks the scanned serials of a completed till sale SOLD (one open sale row each) and registers their warranties.
     * {@code serialsByLine.get(n - 1)} are the serials sent with receipt line {@code n} (null or empty: none). 409 when
     * a serial-tracked line's serials do not match its base quantity, a serial is unknown, not in stock in the
     * register's warehouse or already sold, or serials are sent for an untracked item.
     */
    public void posSaleCompleted(Actor a, String saleId, List<List<String>> serialsByLine) {
        var sale = s.one(
                """
                SELECT s.id,s.number,s.business_date,s.customer_id,s.customer_name,r.warehouse_id
                FROM pos_sales s JOIN pos_registers r ON r.tenant_id=s.tenant_id AND r.id=s.register_id
                WHERE s.tenant_id=? AND s.id=?""",
                a.tenant(),
                saleId);
        String warehouse = str(sale, "warehouse_id");
        String number = str(sale, "number");
        LocalDate soldOn = LocalDate.parse(String.valueOf(sale.get("business_date")));
        var used = new HashSet<String>();
        for (var line : s.list(
                """
                SELECT l.id,l.line_no,l.kind,l.item_id,l.base_quantity,i.sku,i.type,i.serial_tracked,i.serial_format,
                       i.warranty_months,i.warranty_type
                FROM pos_sale_lines l LEFT JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=? AND l.sale_id=? ORDER BY l.line_no""",
                a.tenant(),
                saleId)) {
            int no = ((Number) line.get("line_no")).intValue();
            var sent = serials(serialsByLine, no);
            String prefix = "Line " + no + ": ";
            String sku = str(line, "sku");
            if ("KIT".equals(line.get("type")))
                require(
                        s.list(
                                        """
                                        SELECT 1 FROM item_kit_components k JOIN items c ON c.tenant_id=k.tenant_id AND c.id=k.component_item_id
                                        WHERE k.tenant_id=? AND k.kit_item_id=? AND c.serial_tracked LIMIT 1""",
                                        a.tenant(),
                                        line.get("item_id"))
                                .isEmpty(),
                        prefix + "kit " + sku
                                + " contains a serial-tracked item; sell that item on its own line with its serial number");
            if (!Boolean.TRUE.equals(line.get("serial_tracked"))) {
                require(sent.isEmpty(), prefix + (sku == null ? "a charge" : "SKU " + sku) + " has no serial numbers");
                continue;
            }
            var serials = SerialFormat.checkAll(sent, str(line, "serial_format"), sku);
            requireCount(prefix, sku, dec(line.get("base_quantity")), serials.size());
            for (var serial : serials) {
                var unit = units.lock(a, str(line, "item_id"), serial);
                require(unit != null, prefix + "serial " + serial + " of SKU " + sku + " is not registered");
                require(used.add(str(unit, "id")), "Serial " + serial + " of SKU " + sku + " is on the receipt twice");
                require(
                        !"SOLD".equals(unit.get("status")),
                        "Serial " + serial + " of SKU " + sku + " is already sold");
                require(
                        "IN_STOCK".equals(unit.get("status")),
                        prefix + "serial " + serial + " of SKU " + sku + " is "
                                + SerialQuery.statusLabel(unit.get("status")) + " and cannot be sold");
                require(
                        warehouse.equals(unit.get("warehouse_id")),
                        prefix + "serial " + serial + " of SKU " + sku + " is not in this register's warehouse");
                String saleRow = id();
                s.db().update(
                                """
                                INSERT INTO serial_sales(id,tenant_id,unit_id,pos_sale_id,pos_sale_line_id,customer_id,sold_on,created_by)
                                VALUES(?,?,?,?,?,?,?,?)""",
                                saleRow,
                                a.tenant(),
                                unit.get("id"),
                                saleId,
                                line.get("id"),
                                sale.get("customer_id"),
                                soldOn,
                                a.id());
                units.change(
                        a,
                        unit,
                        new SerialUnits.Change("SOLD", null, null, null, "SOLD", number, "POS_SALE", saleId, ""));
                if (line.get("warranty_months") != null) {
                    int months = ((Number) line.get("warranty_months")).intValue();
                    boolean named = sale.get("customer_id") != null;
                    s.db().update(
                                    """
                                    INSERT INTO warranty_registrations(id,tenant_id,unit_id,serial_sale_id,item_id,warranty_type,months,
                                        starts_on,ends_on,customer_id,customer_name,created_by)
                                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                                    id(),
                                    a.tenant(),
                                    unit.get("id"),
                                    saleRow,
                                    line.get("item_id"),
                                    line.get("warranty_type"),
                                    months,
                                    soldOn,
                                    warrantyEnd(soldOn, months),
                                    sale.get("customer_id"),
                                    named ? sale.get("customer_name") : null,
                                    a.id());
                }
            }
        }
        if (!used.isEmpty())
            s.audit(
                    a,
                    "SERIALS_SOLD",
                    number,
                    used.size() + " serial number" + (used.size() == 1 ? "" : "s") + " sold on receipt " + number,
                    "POS_SALE",
                    saleId);
    }

    /**
     * Brings the returned serials of a posted till return back: the open sale closes (RETURNED), the warranty becomes
     * VOID and the unit waits for inspection (RETURNED) in the register's warehouse. {@code returnNumber} identifies
     * the posted return; {@code serialsByLine.get(n - 1)} are the serials of return line {@code n}.
     */
    public void posReturnPosted(Actor a, String returnNumber, List<List<String>> serialsByLine) {
        var ret = s.one(
                """
                SELECT t.id,t.number,r.warehouse_id
                FROM pos_returns t JOIN pos_registers r ON r.tenant_id=t.tenant_id AND r.id=t.register_id
                WHERE t.tenant_id=? AND t.number=?""",
                a.tenant(),
                returnNumber);
        String number = str(ret, "number");
        String returnId = str(ret, "id");
        var used = new HashSet<String>();
        for (var line : s.list(
                """
                SELECT l.id,l.line_no,l.kind,l.item_id,l.sale_line_id,l.base_quantity,l.restock,i.sku,i.serial_tracked,
                       i.serial_format
                FROM pos_return_lines l LEFT JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=? AND l.return_id=? ORDER BY l.line_no""",
                a.tenant(),
                returnId)) {
            int no = ((Number) line.get("line_no")).intValue();
            var sent = serials(serialsByLine, no);
            String prefix = "Line " + no + ": ";
            String sku = str(line, "sku");
            if (!Boolean.TRUE.equals(line.get("serial_tracked")) || "NONE".equals(line.get("restock"))) {
                require(sent.isEmpty(), prefix + (sku == null ? "a charge" : "SKU " + sku) + " has no serial numbers");
                continue;
            }
            var serials = SerialFormat.checkAll(sent, str(line, "serial_format"), sku);
            requireCount(prefix, sku, dec(line.get("base_quantity")), serials.size());
            for (var serial : serials) {
                var unit = units.lock(a, str(line, "item_id"), serial);
                require(unit != null, prefix + "serial " + serial + " of SKU " + sku + " is not registered");
                require(used.add(str(unit, "id")), "Serial " + serial + " of SKU " + sku + " is returned twice");
                require(
                        "SOLD".equals(unit.get("status")),
                        prefix + "serial " + serial + " of SKU " + sku + " is "
                                + SerialQuery.statusLabel(unit.get("status")) + ", not sold");
                var open = s.one(
                        "SELECT * FROM serial_sales WHERE tenant_id=? AND unit_id=? AND ended_at IS NULL FOR UPDATE",
                        a.tenant(),
                        unit.get("id"));
                if (line.get("sale_line_id") != null)
                    require(
                            line.get("sale_line_id").equals(open.get("pos_sale_line_id")),
                            prefix + "serial " + serial + " of SKU " + sku + " was not sold on this receipt line");
                close(a, open, "RETURNED", returnId);
                units.change(
                        a,
                        unit,
                        new SerialUnits.Change(
                                "RETURNED",
                                str(ret, "warehouse_id"),
                                null,
                                null,
                                "RETURNED",
                                number,
                                "POS_RETURN",
                                returnId,
                                ""));
            }
        }
        if (!used.isEmpty())
            s.audit(
                    a,
                    "SERIALS_RETURNED",
                    number,
                    used.size() + " serial number" + (used.size() == 1 ? "" : "s") + " returned on " + number
                            + "; awaiting inspection",
                    "POS_RETURN",
                    returnId);
    }

    /** A post-voided receipt never happened: its units go straight back IN_STOCK and their warranties become VOID. */
    public void posSaleVoided(Actor a, String saleId, String returnId) {
        var sale = s.one(
                """
                SELECT s.number,r.warehouse_id FROM pos_sales s
                JOIN pos_registers r ON r.tenant_id=s.tenant_id AND r.id=s.register_id
                WHERE s.tenant_id=? AND s.id=?""",
                a.tenant(),
                saleId);
        int n = 0;
        for (var open : s.list(
                "SELECT * FROM serial_sales WHERE tenant_id=? AND pos_sale_id=? AND ended_at IS NULL ORDER BY id FOR UPDATE",
                a.tenant(),
                saleId)) {
            var unit = units.lock(a, str(open, "unit_id"));
            close(a, open, "VOIDED", returnId);
            units.change(
                    a,
                    unit,
                    new SerialUnits.Change(
                            "IN_STOCK",
                            str(sale, "warehouse_id"),
                            null,
                            null,
                            "SALE_VOIDED",
                            str(sale, "number"),
                            "POS_SALE",
                            saleId,
                            ""));
            n++;
        }
        if (n > 0)
            s.audit(
                    a,
                    "SERIALS_SALE_VOIDED",
                    str(sale, "number"),
                    n + " serial number" + (n == 1 ? "" : "s") + " back in stock after the post-void of "
                            + sale.get("number"),
                    "POS_SALE",
                    saleId);
    }

    private void close(Actor a, Map<String, Object> open, String reason, String returnId) {
        s.db().update(
                        "UPDATE serial_sales SET ended_at=now(),ended_by=?,end_reason=?,pos_return_id=? WHERE tenant_id=? AND id=?",
                        a.id(),
                        reason,
                        returnId,
                        a.tenant(),
                        open.get("id"));
        s.db().update(
                        "UPDATE warranty_registrations SET status='VOID',void_reason=?,voided_at=now() WHERE tenant_id=? AND serial_sale_id=? AND status='ACTIVE'",
                        reason,
                        a.tenant(),
                        open.get("id"));
    }

    // ------------------------------------------------------------------ transfers

    /**
     * Moves the units assigned to a transfer being posted to the destination warehouse and lot of their line. 409 while
     * a serial-tracked line is not fully assigned. Call after the destination lots are written.
     */
    public void transferPosted(Actor a, String transferId) {
        var t = s.one("SELECT number,to_warehouse_id FROM stock_transfers WHERE tenant_id=? AND id=?", a.tenant(), transferId);
        String number = str(t, "number");
        int n = 0;
        for (var line : s.list(
                """
                SELECT tl.line_no,tl.quantity,tl.destination_lot_id,i.sku,i.serial_tracked,
                       (SELECT COUNT(*) FROM serial_transfer_units x
                        WHERE x.tenant_id=tl.tenant_id AND x.transfer_id=tl.transfer_id AND x.line_no=tl.line_no) AS assigned
                FROM stock_transfer_lines tl JOIN items i ON i.tenant_id=tl.tenant_id AND i.id=tl.item_id
                WHERE tl.tenant_id=? AND tl.transfer_id=? ORDER BY tl.line_no""",
                a.tenant(),
                transferId)) {
            long assigned = ((Number) line.get("assigned")).longValue();
            if (!Boolean.TRUE.equals(line.get("serial_tracked")) && assigned == 0) continue;
            require(
                    dec(line.get("quantity")).compareTo(BigDecimal.valueOf(assigned)) == 0,
                    "Line " + line.get("line_no") + ": assign the serial numbers of SKU " + line.get("sku")
                            + " before posting");
            for (var unit : s.list(
                    """
                    SELECT u.* FROM serial_units u JOIN serial_transfer_units x ON x.tenant_id=u.tenant_id AND x.unit_id=u.id
                    WHERE x.tenant_id=? AND x.transfer_id=? AND x.line_no=? ORDER BY u.serial_no FOR UPDATE OF u""",
                    a.tenant(),
                    transferId,
                    line.get("line_no"))) {
                require(
                        "RESERVED".equals(unit.get("status")) && transferId.equals(unit.get("reserved_transfer_id")),
                        "Serial " + unit.get("serial_no") + " is no longer reserved for transfer " + number);
                units.change(
                        a,
                        unit,
                        new SerialUnits.Change(
                                "IN_STOCK",
                                str(t, "to_warehouse_id"),
                                str(line, "destination_lot_id"),
                                null,
                                "TRANSFERRED",
                                number,
                                "TRANSFER",
                                transferId,
                                ""));
                n++;
            }
        }
        if (n > 0)
            s.audit(
                    a,
                    "SERIALS_TRANSFERRED",
                    number,
                    n + " serial number" + (n == 1 ? "" : "s") + " moved with transfer " + number,
                    "STOCK_TRANSFER",
                    transferId);
    }

    /** Releases the units reserved for a cancelled draft transfer (back IN_STOCK where they are). */
    public void transferCancelled(Actor a, String transferId) {
        String number = str(
                s.one("SELECT number FROM stock_transfers WHERE tenant_id=? AND id=?", a.tenant(), transferId),
                "number");
        for (var unit : s.list(
                "SELECT * FROM serial_units WHERE tenant_id=? AND reserved_transfer_id=? ORDER BY serial_no FOR UPDATE",
                a.tenant(),
                transferId)) service.release(a, unit, number, transferId);
    }

    // ------------------------------------------------------------------ rules

    /** The warranty's last covered day: the start plus the months, less one day. */
    public static LocalDate warrantyEnd(LocalDate start, int months) {
        return start.plusMonths(months).minusDays(1);
    }

    private static List<String> serials(List<List<String>> byLine, int lineNo) {
        if (byLine == null || lineNo < 1 || lineNo > byLine.size()) return List.of();
        var v = byLine.get(lineNo - 1);
        return v == null ? List.of() : v;
    }

    private static void requireCount(String prefix, String sku, BigDecimal base, int count) {
        require(
                base.compareTo(BigDecimal.valueOf(count)) == 0,
                prefix + "SKU " + sku + " is serial-tracked: scan " + base.stripTrailingZeros().toPlainString()
                        + " serial number" + (base.compareTo(BigDecimal.ONE) == 0 ? "" : "s") + ", not " + count);
    }
}
