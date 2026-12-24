package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.stereotype.Component;

/**
 * V112 (MB-6b): the narrow calls existing flows make so serial units follow the stock. Each runs inside the caller's
 * command transaction (after the caller has locked the tenant) and does nothing for documents without serial-tracked
 * items, so untracked sales, returns and transfers behave exactly as before.
 *
 * <ul>
 *   <li>{@link #saleLots}: {@code PosSaleService.complete}, before the stock issue: a tracked line issues the lots its
 *       scanned units belong to (not FEFO), and only sellable ones.
 *   <li>{@link #posSaleCompleted}: {@code PosSaleService.complete}, after the receipt lines are written.
 *   <li>{@link #posReturnPosted}: {@code PosReturnService.create}, after the return is posted.
 *   <li>{@link #posSaleVoided}: {@code PosReturnService.postVoid}, after the reversing return is posted.
 *   <li>{@link #transferPosted} / {@link #transferCancelled}: {@code TransferService.post} (after the destination
 *       lots exist) and {@code TransferService.cancel}.
 *   <li>{@link #refuseInPickup}: {@code PosPickupService.create}: a pickup order cannot hold a tracked item.
 * </ul>
 *
 * <p>A unit always names its lot, so units and lot balances move together: a sale issues the units' lots, a transfer
 * moves units with their source lot, a return puts each unit with the lot its stock went back to and a void with the
 * lot it was sold from.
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
     * The lots a till line of a serial-tracked item must issue: lot id → base units, from the line's scanned units.
     * Null for an item without serial tracking (the till issues FEFO as before). 409 when the serials do not match the
     * line's base quantity, or a unit is unknown, not in stock in the register's warehouse, or in a lot on quality hold
     * (quarantine), rejected or expired on {@code date}. {@code PosLedger.issueFrom} then checks recall holds and free
     * stock.
     */
    public Map<String, BigDecimal> saleLots(
            Actor a,
            int lineNo,
            String itemId,
            String warehouseId,
            BigDecimal base,
            List<String> sent,
            LocalDate date) {
        var item = s.one(
                "SELECT sku,serial_tracked,serial_format FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
        if (!Boolean.TRUE.equals(item.get("serial_tracked"))) return null;
        String prefix = "Line " + lineNo + ": ";
        String sku = str(item, "sku");
        var serials = SerialFormat.checkAll(sent, str(item, "serial_format"), sku);
        requireCount(prefix, sku, base, serials.size());
        var lots = new LinkedHashMap<String, BigDecimal>();
        for (var serial : serials) {
            var unit = units.lock(a, itemId, serial);
            String what = prefix + "serial " + serial + " of SKU " + sku;
            require(unit != null, what + " is not registered");
            require(!"SOLD".equals(unit.get("status")), "Serial " + serial + " of SKU " + sku + " is already sold");
            require(
                    "IN_STOCK".equals(unit.get("status")),
                    what + " is " + SerialQuery.statusLabel(unit.get("status")) + " and cannot be sold");
            require(warehouseId.equals(unit.get("warehouse_id")), what + " is not in this register's warehouse");
            var lot = s.one(
                    "SELECT number,status,expiry_date FROM lots WHERE tenant_id=? AND in_company(lots.company_id) AND id=?",
                    a.tenant(),
                    unit.get("lot_id"));
            String inLot = what + " is in lot " + lot.get("number");
            require(
                    !"QUARANTINE".equals(lot.get("status")),
                    inLot
                            + ", which is on quality hold (quarantine); it cannot be sold until quality releases the lot");
            require(!"REJECTED".equals(lot.get("status")), inLot + ", which is rejected and cannot be sold");
            require(
                    lot.get("expiry_date") == null
                            || !LocalDate.parse(String.valueOf(lot.get("expiry_date")))
                                    .isBefore(date),
                    inLot + ", which expired on " + lot.get("expiry_date"));
            RecallHolds.requireFree(s, a, str(unit, "lot_id"), lot.get("number"), "sold");
            lots.merge(str(unit, "lot_id"), BigDecimal.ONE, BigDecimal::add);
        }
        return lots;
    }

    /**
     * Marks the scanned serials of a completed till sale SOLD (one open sale row each) and registers their warranties.
     * {@code serialsByLine.get(n - 1)} are the serials sent with receipt line {@code n} (null or empty: none). 409 when
     * a serial-tracked line's serials do not match its base quantity, a serial is unknown, not in stock in the
     * register's warehouse or already sold, or serials are sent for an untracked item.
     */
    public void posSaleCompleted(Actor a, String saleId, List<List<String>> serialsByLine) {
        var sale = s.one("""
                SELECT s.id,s.number,s.business_date,s.customer_id,s.customer_name,r.warehouse_id
                FROM pos_sales s JOIN pos_registers r ON r.tenant_id=s.tenant_id AND r.id=s.register_id
                WHERE s.tenant_id=? AND s.id=?""", a.tenant(), saleId);
        String warehouse = str(sale, "warehouse_id");
        String number = str(sale, "number");
        LocalDate soldOn = LocalDate.parse(String.valueOf(sale.get("business_date")));
        var used = new HashSet<String>();
        for (var line : s.list("""
                SELECT l.id,l.line_no,l.kind,l.item_id,l.base_quantity,i.sku,i.type,i.serial_tracked,i.serial_format,
                       i.warranty_months,i.warranty_type
                FROM pos_sale_lines l LEFT JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=? AND l.sale_id=? ORDER BY l.line_no""", a.tenant(), saleId)) {
            int no = ((Number) line.get("line_no")).intValue();
            var sent = serials(serialsByLine, no);
            String prefix = "Line " + no + ": ";
            String sku = str(line, "sku");
            if ("KIT".equals(line.get("type")))
                require(
                        s.list("""
                                        SELECT 1 FROM item_kit_components k JOIN items c ON c.tenant_id=k.tenant_id AND c.id=k.component_item_id
                                        WHERE k.tenant_id=? AND k.kit_item_id=? AND c.serial_tracked LIMIT 1""", a.tenant(), line.get("item_id")).isEmpty(),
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
                require(!"SOLD".equals(unit.get("status")), "Serial " + serial + " of SKU " + sku + " is already sold");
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
                        new SerialUnits.Change(
                                "SOLD", null, str(unit, "lot_id"), null, "SOLD", number, "POS_SALE", saleId, ""));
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
     * Brings the returned serials of a posted till return back, each with the lot its stock went back to (the original
     * lot, or the return's quarantine lot) in that lot's warehouse, awaiting inspection (RETURNED); the open sale closes
     * and the warranty becomes VOID. {@code serialsByLine.get(n - 1)} are the serials of return line {@code n}.
     *
     * <ul>
     *   <li>Against a receipt: each serial must be sold on that receipt line. A line sold before the item was tracked
     *       (no serials recorded) takes none; its stock goes back as unregistered stock of the lot.
     *   <li>Without a receipt: a serial still sold on a receipt is refused (return it against that receipt); an unknown
     *       serial (sold before tracking) is registered on the return's quarantine lot.
     * </ul>
     */
    public void posReturnPosted(Actor a, String returnNumber, List<List<String>> serialsByLine) {
        var ret = s.one("SELECT id,number FROM pos_returns WHERE tenant_id=? AND number=?", a.tenant(), returnNumber);
        String number = str(ret, "number");
        String returnId = str(ret, "id");
        var used = new HashSet<String>();
        int count = 0;
        for (var line : s.list("""
                SELECT l.id,l.line_no,l.kind,l.item_id,l.sale_line_id,l.base_quantity,l.restock,i.sku,i.serial_tracked,
                       i.serial_format,
                       (SELECT COUNT(*) FROM serial_sales ss
                        WHERE ss.tenant_id=l.tenant_id AND ss.pos_sale_line_id=l.sale_line_id) AS sold_with_serials
                FROM pos_return_lines l LEFT JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=? AND l.return_id=? ORDER BY l.line_no""", a.tenant(), returnId)) {
            int no = ((Number) line.get("line_no")).intValue();
            var sent = serials(serialsByLine, no);
            String prefix = "Line " + no + ": ";
            String sku = str(line, "sku");
            boolean receipted = line.get("sale_line_id") != null;
            boolean tracked = Boolean.TRUE.equals(line.get("serial_tracked")) && !"NONE".equals(line.get("restock"));
            if (tracked && receipted && ((Number) line.get("sold_with_serials")).longValue() == 0) {
                require(
                        sent.isEmpty(),
                        prefix + "SKU " + sku
                                + " was sold before its serial numbers were tracked; return it without serial numbers");
                continue;
            }
            if (!tracked) {
                require(sent.isEmpty(), prefix + (sku == null ? "a charge" : "SKU " + sku) + " has no serial numbers");
                continue;
            }
            String format = str(line, "serial_format");
            var serials = SerialFormat.checkAll(sent, format, sku);
            requireCount(prefix, sku, dec(line.get("base_quantity")), serials.size());

            var known = new ArrayList<Map<String, Object>>();
            var opens = new ArrayList<Map<String, Object>>();
            var fresh = new ArrayList<String>();
            for (var serial : serials) {
                String what = prefix + "serial " + serial + " of SKU " + sku;
                var unit = units.lock(a, str(line, "item_id"), serial);
                if (unit == null && !receipted) {
                    String owner = SerialFormat.IMEI.equals(format) ? units.imeiOwner(a, serial) : null;
                    require(owner == null, prefix + "IMEI " + serial + " is registered to SKU " + owner);
                    fresh.add(serial);
                    continue;
                }
                require(unit != null, what + " is not registered");
                require(used.add(str(unit, "id")), "Serial " + serial + " of SKU " + sku + " is returned twice");
                require(
                        "SOLD".equals(unit.get("status")),
                        what + " is " + SerialQuery.statusLabel(unit.get("status")) + ", not sold");
                var open = s.one("""
                        SELECT ss.*,ps.number AS sale_number FROM serial_sales ss
                        JOIN pos_sales ps ON ps.tenant_id=ss.tenant_id AND ps.id=ss.pos_sale_id
                        WHERE ss.tenant_id=? AND ss.unit_id=? AND ss.ended_at IS NULL FOR UPDATE OF ss""", a.tenant(), unit.get("id"));
                require(
                        receipted,
                        what + " was sold on receipt " + open.get("sale_number") + "; return it against that receipt");
                require(
                        line.get("sale_line_id").equals(open.get("pos_sale_line_id")),
                        what + " was not sold on this receipt line");
                known.add(unit);
                opens.add(open);
            }

            // Where the line's stock went back: lot -> base units still free for a unit, in restock order.
            var room = new LinkedHashMap<String, Integer>();
            var warehouseOf = new HashMap<String, String>();
            for (var p : s.list("""
                    SELECT rl.lot_id,rl.quantity,l.warehouse_id FROM pos_return_lots rl
                    JOIN lots l ON l.tenant_id=rl.tenant_id AND in_company(l.company_id) AND l.id=rl.lot_id
                    WHERE rl.tenant_id=? AND rl.return_line_id=? ORDER BY rl.id""", a.tenant(), line.get("id"))) {
                room.merge(str(p, "lot_id"), dec(p.get("quantity")).intValueExact(), Integer::sum);
                warehouseOf.put(str(p, "lot_id"), str(p, "warehouse_id"));
            }
            require(
                    room.values().stream().mapToInt(Integer::intValue).sum() == serials.size(),
                    prefix + "the restocked quantity of SKU " + sku + " does not match its serial numbers");
            // A unit goes back to the lot it was sold from when that lot took stock back, else to the next with room.
            var place = new String[known.size()];
            for (int i = 0; i < known.size(); i++) {
                String own = str(known.get(i), "lot_id");
                if (room.getOrDefault(own, 0) > 0) {
                    room.merge(own, -1, Integer::sum);
                    place[i] = own;
                }
            }
            for (int i = 0; i < known.size(); i++) if (place[i] == null) place[i] = take(room);
            for (int i = 0; i < known.size(); i++) {
                close(a, opens.get(i), "RETURNED", returnId);
                units.change(
                        a,
                        known.get(i),
                        new SerialUnits.Change(
                                "RETURNED",
                                warehouseOf.get(place[i]),
                                place[i],
                                null,
                                "RETURNED",
                                number,
                                "POS_RETURN",
                                returnId,
                                ""));
            }
            // Serials sold before tracking, returned without a receipt: registered on the quarantine lot.
            var freshByLot = new LinkedHashMap<String, List<String>>();
            for (var serial : fresh)
                freshByLot.computeIfAbsent(take(room), k -> new ArrayList<>()).add(serial);
            for (var e : freshByLot.entrySet()) {
                String registration = id();
                s.db().update(
                                "INSERT INTO serial_registrations(id,tenant_id,lot_id,item_id,warehouse_id,quantity,created_by) VALUES(?,?,?,?,?,?,?)",
                                registration,
                                a.tenant(),
                                e.getKey(),
                                line.get("item_id"),
                                warehouseOf.get(e.getKey()),
                                e.getValue().size(),
                                a.id());
                for (var serial : e.getValue())
                    units.create(
                            a,
                            str(line, "item_id"),
                            serial,
                            SerialFormat.IMEI.equals(format),
                            "RETURNED",
                            warehouseOf.get(e.getKey()),
                            e.getKey(),
                            registration,
                            number,
                            "POS_RETURN",
                            returnId);
            }
            count += serials.size();
        }
        if (count > 0)
            s.audit(
                    a,
                    "SERIALS_RETURNED",
                    number,
                    count + " serial number" + (count == 1 ? "" : "s") + " returned on " + number
                            + "; awaiting inspection",
                    "POS_RETURN",
                    returnId);
    }

    private static String take(Map<String, Integer> room) {
        for (var e : room.entrySet())
            if (e.getValue() > 0) {
                e.setValue(e.getValue() - 1);
                return e.getKey();
            }
        throw new IllegalStateException("No restocked lot left for a returned serial");
    }

    /** A post-voided receipt never happened: its units go straight back IN_STOCK and their warranties become VOID. */
    public void posSaleVoided(Actor a, String saleId, String returnId) {
        var sale = s.one("SELECT number FROM pos_sales WHERE tenant_id=? AND id=?", a.tenant(), saleId);
        int n = 0;
        for (var open : s.list(
                "SELECT * FROM serial_sales WHERE tenant_id=? AND pos_sale_id=? AND ended_at IS NULL ORDER BY id FOR UPDATE",
                a.tenant(),
                saleId)) {
            var unit = units.lock(a, str(open, "unit_id"));
            // The void restocks every lot the receipt issued, so each unit goes back to the lot it was sold from.
            String warehouse = str(
                    s.one(
                            "SELECT warehouse_id FROM lots WHERE tenant_id=? AND in_company(lots.company_id) AND id=?",
                            a.tenant(),
                            unit.get("lot_id")),
                    "warehouse_id");
            close(a, open, "VOIDED", returnId);
            units.change(
                    a,
                    unit,
                    new SerialUnits.Change(
                            "IN_STOCK",
                            warehouse,
                            str(unit, "lot_id"),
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
        var t = s.one(
                "SELECT number,to_warehouse_id FROM stock_transfers WHERE tenant_id=? AND in_company(stock_transfers.company_id) AND id=?",
                a.tenant(),
                transferId);
        String number = str(t, "number");
        int n = 0;
        for (var line : s.list("""
                SELECT tl.line_no,tl.quantity,tl.source_lot_id,tl.destination_lot_id,i.sku,i.serial_tracked,
                       (SELECT COUNT(*) FROM serial_transfer_units x
                        WHERE x.tenant_id=tl.tenant_id AND x.transfer_id=tl.transfer_id AND x.line_no=tl.line_no) AS assigned
                FROM stock_transfer_lines tl JOIN items i ON i.tenant_id=tl.tenant_id AND i.id=tl.item_id
                WHERE tl.tenant_id=? AND in_company(tl.company_id) AND tl.transfer_id=? ORDER BY tl.line_no""", a.tenant(), transferId)) {
            long assigned = ((Number) line.get("assigned")).longValue();
            if (!Boolean.TRUE.equals(line.get("serial_tracked")) && assigned == 0) continue;
            require(
                    dec(line.get("quantity")).compareTo(BigDecimal.valueOf(assigned)) == 0,
                    "Line " + line.get("line_no") + ": assign the serial numbers of SKU " + line.get("sku")
                            + " before posting");
            for (var unit : s.list("""
                    SELECT u.* FROM serial_units u JOIN serial_transfer_units x ON x.tenant_id=u.tenant_id AND x.unit_id=u.id
                    WHERE x.tenant_id=? AND x.transfer_id=? AND x.line_no=? ORDER BY u.serial_no FOR UPDATE OF u""", a.tenant(), transferId, line.get("line_no"))) {
                require(
                        "RESERVED".equals(unit.get("status")) && transferId.equals(unit.get("reserved_transfer_id")),
                        "Serial " + unit.get("serial_no") + " is no longer reserved for transfer " + number);
                require(
                        line.get("source_lot_id").equals(unit.get("lot_id")),
                        "Serial " + unit.get("serial_no") + " is not in the source lot of line " + line.get("line_no"));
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
                s.one(
                        "SELECT number FROM stock_transfers WHERE tenant_id=? AND in_company(stock_transfers.company_id) AND id=?",
                        a.tenant(),
                        transferId),
                "number");
        for (var unit : s.list(
                "SELECT * FROM serial_units WHERE tenant_id=? AND reserved_transfer_id=? ORDER BY serial_no FOR UPDATE",
                a.tenant(),
                transferId)) service.release(a, unit, number, transferId);
    }

    // ------------------------------------------------------------------ pickups

    /**
     * A pickup order cannot hold a serial-tracked item (or a kit with one): its serials are scanned when it is sold, and
     * a reservation would hold FEFO stock rather than the units. 409 naming the SKU.
     */
    public void refuseInPickup(Actor a, List<String> itemIds) {
        for (var itemId : new java.util.LinkedHashSet<>(itemIds)) {
            var item =
                    s.one("SELECT sku,type,serial_tracked FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
            require(
                    !Boolean.TRUE.equals(item.get("serial_tracked")),
                    "SKU " + item.get("sku") + " is serial-tracked: sell it at the till with its serial numbers; a"
                            + " pickup order cannot hold it");
            if ("KIT".equals(item.get("type")))
                require(
                        s.list("""
                                        SELECT 1 FROM item_kit_components k JOIN items c ON c.tenant_id=k.tenant_id AND c.id=k.component_item_id
                                        WHERE k.tenant_id=? AND k.kit_item_id=? AND c.serial_tracked LIMIT 1""", a.tenant(), itemId).isEmpty(),
                        "Kit " + item.get("sku") + " contains a serial-tracked item; a pickup order cannot hold it");
        }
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
                prefix + "SKU " + sku + " is serial-tracked: scan "
                        + base.stripTrailingZeros().toPlainString() + " serial number"
                        + (base.compareTo(BigDecimal.ONE) == 0 ? "" : "s") + ", not " + count);
    }
}
