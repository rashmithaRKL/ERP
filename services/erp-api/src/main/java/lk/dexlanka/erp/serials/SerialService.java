package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V112 (MB-6b) serial commands: item serial settings and warranty terms, serial registration on a lot, the serial
 * assignment of a draft stock transfer, inspection/defect/scrap decisions and the customer of a warranty. Till sales,
 * returns and transfer postings change units through {@link SerialHooks}.
 */
@Service
public class SerialService {
    private final Store s;
    private final SerialUnits units;
    private final SerialQuery query;

    SerialService(Store s, SerialUnits units, SerialQuery query) {
        this.s = s;
        this.units = units;
        this.query = query;
    }

    // ------------------------------------------------------------------ item settings

    @Transactional
    public Map<String, Object> settings(Actor a, String itemId, SerialCommands.Settings c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "serial-settings:" + itemId, c, () -> {
            var item = s.one("SELECT * FROM items WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), itemId);
            String sku = str(item, "sku");
            boolean tracked = c.serialTracked();
            require(
                    (c.warrantyMonths() == null) == (c.warrantyType() == null),
                    "Give both the warranty months and the warranty type, or neither");
            if (tracked) {
                require(
                        ItemTypes.stocked(item.get("type")),
                        "SKU " + sku + " is a " + label(item.get("type"))
                                + " item; only stocked items track serial numbers");
                var unit = s.list(
                        "SELECT kind,decimals FROM units WHERE tenant_id=? AND code=?", a.tenant(), item.get("uom"));
                require(
                        !unit.isEmpty()
                                && "COUNT".equals(unit.getFirst().get("kind"))
                                && ((Number) unit.getFirst().get("decimals")).intValue() == 0,
                        "SKU " + sku + " needs a whole count base unit (such as pcs) to track serial numbers");
                // V122: a pickup order cannot hold a tracked item, so one already holding it could never be collected.
                if (!Boolean.TRUE.equals(item.get("serial_tracked")))
                    require(
                            s.list("""
                                            SELECT 1 FROM pos_pickup_lines l
                                            JOIN pos_pickup_orders o ON o.tenant_id=l.tenant_id AND o.id=l.pickup_id
                                            WHERE l.tenant_id=? AND l.item_id=? AND o.status='OPEN' LIMIT 1""", a.tenant(), itemId).isEmpty(),
                            "SKU " + sku + " is on an open pickup order; collect or cancel it first (a pickup order"
                                    + " cannot hold an item whose units have their own codes)");
            }
            if (!tracked && Boolean.TRUE.equals(item.get("serial_tracked")))
                require(
                        s.list(
                                        "SELECT 1 FROM serial_units WHERE tenant_id=? AND item_id=? AND status<>'SCRAPPED' LIMIT 1",
                                        a.tenant(),
                                        itemId)
                                .isEmpty(),
                        "SKU " + sku + " has serial-tracked units in stock or sold; tracking stays on");
            if (!c.serialFormat().equals(item.get("serial_format")))
                require(
                        s.list("SELECT 1 FROM serial_units WHERE tenant_id=? AND item_id=? LIMIT 1", a.tenant(), itemId)
                                .isEmpty(),
                        "SKU " + sku + " already has serial numbers; its serial format is fixed");
            var before = Store.values(
                    "serialTracked", item.get("serial_tracked"),
                    "serialFormat", item.get("serial_format"),
                    "warrantyMonths", item.get("warranty_months"),
                    "warrantyType", item.get("warranty_type"));
            s.db().update(
                            "UPDATE items SET serial_tracked=?,serial_format=?,warranty_months=?,warranty_type=? WHERE tenant_id=? AND id=?",
                            tracked,
                            c.serialFormat(),
                            c.warrantyMonths(),
                            c.warrantyType(),
                            a.tenant(),
                            itemId);
            var after = Store.values(
                    "serialTracked", tracked,
                    "serialFormat", c.serialFormat(),
                    "warrantyMonths", c.warrantyMonths(),
                    "warrantyType", c.warrantyType());
            s.audit(
                    a,
                    "ITEM_SERIAL_SETTINGS_UPDATED",
                    sku,
                    (tracked ? "Serial numbers tracked (" + c.serialFormat() + ")" : "Serial numbers not tracked")
                            + (c.warrantyMonths() == null
                                    ? " · no warranty"
                                    : " · " + c.warrantyMonths() + "-month "
                                            + c.warrantyType().toLowerCase(Locale.ROOT) + " warranty"),
                    "ITEM",
                    itemId,
                    before,
                    after);
            var out = new LinkedHashMap<String, Object>();
            out.put("itemId", itemId);
            out.put("serialTracked", tracked);
            out.put("serialFormat", c.serialFormat());
            out.put("warrantyMonths", c.warrantyMonths());
            out.put("warrantyType", c.warrantyType());
            return out;
        });
    }

    // ------------------------------------------------------------------ registration

    @Transactional
    public Map<String, Object> register(Actor a, SerialCommands.Registration c, String key) {
        a.allow("WAREHOUSE");
        return s.once(a, key, "serial-register:" + c.lotId(), c, () -> {
            var lot = s.one("""
                    SELECT l.*,i.sku,i.serial_tracked,i.serial_format,i.uom,COALESCE(b.quantity,0) AS on_hand,
                           (SELECT COUNT(*) FROM serial_units u
                            WHERE u.tenant_id=l.tenant_id AND u.lot_id=l.id AND u.status<>'SOLD') AS registered
                    FROM lots l
                    JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                    LEFT JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.id=? FOR UPDATE OF l""", a.tenant(), c.lotId());
            String sku = str(lot, "sku");
            String number = str(lot, "number");
            require(
                    Boolean.TRUE.equals(lot.get("serial_tracked")),
                    "SKU " + sku + " does not track serial numbers; switch tracking on in its serial settings first");
            require(
                    !"REJECTED".equals(lot.get("status")),
                    "Lot " + number + " is rejected; its stock takes no serial numbers");
            // A lot takes serials for its stock that has no unit yet: units sold from it have left, units returned or
            // transferred into it count (so a return or transfer lot never takes a second, phantom set).
            BigDecimal onHand = dec(lot.get("on_hand"));
            BigDecimal open = onHand.subtract(BigDecimal.valueOf(((Number) lot.get("registered")).longValue()));
            require(onHand.signum() > 0, "Lot " + number + " has no stock on hand to register");
            require(
                    open.signum() > 0,
                    "Lot " + number + ": all " + plain(onHand) + " " + lot.get("uom") + " already have serial numbers");
            var serials = SerialFormat.checkAll(c.serials(), str(lot, "serial_format"), sku);
            require(
                    BigDecimal.valueOf(serials.size()).compareTo(open) <= 0,
                    "Lot " + number + " has " + plain(open) + " " + lot.get("uom") + " of SKU " + sku
                            + " without serial numbers: enter at most " + plain(open) + ", not " + serials.size());
            boolean imei = SerialFormat.IMEI.equals(lot.get("serial_format"));
            for (var serial : serials) {
                require(
                        s.list(
                                        "SELECT 1 FROM serial_units WHERE tenant_id=? AND item_id=? AND serial_no=?",
                                        a.tenant(),
                                        lot.get("item_id"),
                                        serial)
                                .isEmpty(),
                        "Serial " + serial + " of SKU " + sku + " is already registered");
                String owner = imei ? units.imeiOwner(a, serial) : null;
                require(owner == null, "IMEI " + serial + " is already registered to SKU " + owner);
            }
            String registration = id();
            s.db().update(
                            "INSERT INTO serial_registrations(id,tenant_id,lot_id,item_id,warehouse_id,quantity,created_by) VALUES(?,?,?,?,?,?,?)",
                            registration,
                            a.tenant(),
                            c.lotId(),
                            lot.get("item_id"),
                            lot.get("warehouse_id"),
                            serials.size(),
                            a.id());
            var created = new ArrayList<Map<String, Object>>();
            for (var serial : serials) {
                String unit = units.create(
                        a,
                        str(lot, "item_id"),
                        serial,
                        imei,
                        "IN_STOCK",
                        str(lot, "warehouse_id"),
                        c.lotId(),
                        registration,
                        number,
                        "LOT",
                        c.lotId());
                var u = new LinkedHashMap<String, Object>();
                u.put("id", unit);
                u.put("serial", serial);
                created.add(u);
            }
            s.audit(
                    a,
                    "SERIALS_REGISTERED",
                    number,
                    serials.size() + " serial number" + (serials.size() == 1 ? "" : "s") + " of SKU " + sku
                            + " registered on lot " + number,
                    "LOT",
                    c.lotId());
            var out = new LinkedHashMap<String, Object>();
            out.put("id", registration);
            out.put("lotId", c.lotId());
            out.put("lotNumber", number);
            out.put("itemId", lot.get("item_id"));
            out.put("warehouseId", lot.get("warehouse_id"));
            out.put("count", serials.size());
            out.put("unregistered", open.intValue() - serials.size());
            out.put("units", created);
            return out;
        });
    }

    // ------------------------------------------------------------------ transfers

    @Transactional
    public Map<String, Object> assignTransfer(
            Actor a, String transferId, SerialCommands.TransferSerials c, String key) {
        a.allow("WAREHOUSE", "PLANNER");
        return s.once(a, key, "serial-transfer:" + transferId, c, () -> {
            var t = s.one(
                    "SELECT * FROM stock_transfers WHERE tenant_id=? AND in_company(stock_transfers.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    transferId);
            require("DRAFT".equals(t.get("status")), "Only a draft transfer's serial numbers can change");
            String number = str(t, "number");
            String from = str(t, "from_warehouse_id");
            var fromName =
                    str(s.one("SELECT name FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), from), "name");
            s.db().update(
                            "DELETE FROM serial_transfer_units WHERE tenant_id=? AND transfer_id=?",
                            a.tenant(),
                            transferId);
            var seenLines = new HashSet<String>();
            var assigned = new HashSet<String>();
            int total = 0;
            for (var l : c.lines()) {
                var line = s.list("""
                        SELECT tl.*,i.sku,i.serial_tracked,i.serial_format,sl.number AS source_lot_number
                        FROM stock_transfer_lines tl
                        JOIN items i ON i.tenant_id=tl.tenant_id AND i.id=tl.item_id
                        JOIN lots sl ON sl.tenant_id=tl.tenant_id AND in_company(sl.company_id) AND sl.id=tl.source_lot_id
                        WHERE tl.tenant_id=? AND in_company(tl.company_id) AND tl.transfer_id=? AND tl.id=?""", a.tenant(), transferId, l.lineId());
                require(!line.isEmpty(), "Line " + l.lineId() + " is not a line of transfer " + number);
                var row = line.getFirst();
                String prefix = "Line " + row.get("line_no") + ": ";
                String sku = str(row, "sku");
                require(seenLines.add(l.lineId()), prefix + "the line appears more than once");
                require(
                        Boolean.TRUE.equals(row.get("serial_tracked")),
                        prefix + "SKU " + sku + " does not track serial numbers");
                var serials = SerialFormat.checkAll(l.serials(), str(row, "serial_format"), sku);
                BigDecimal qty = dec(row.get("quantity"));
                require(
                        qty.compareTo(BigDecimal.valueOf(serials.size())) == 0,
                        prefix + "transferring " + qty.stripTrailingZeros().toPlainString() + " of SKU " + sku
                                + " needs " + qty.stripTrailingZeros().toPlainString() + " serial numbers, not "
                                + serials.size());
                for (var serial : serials) {
                    var unit = units.lock(a, str(row, "item_id"), serial);
                    require(unit != null, prefix + "serial " + serial + " of SKU " + sku + " is not registered");
                    require(
                            assigned.add(str(unit, "id")),
                            "Serial " + serial + " of SKU " + sku + " is assigned to more than one line");
                    boolean mine = "RESERVED".equals(unit.get("status"))
                            && transferId.equals(unit.get("reserved_transfer_id"));
                    require(
                            mine || "IN_STOCK".equals(unit.get("status")),
                            prefix + "serial " + serial + " of SKU " + sku + " is "
                                    + SerialQuery.statusLabel(unit.get("status")) + " and cannot be transferred");
                    require(
                            from.equals(unit.get("warehouse_id")),
                            prefix + "serial " + serial + " of SKU " + sku + " is not in " + fromName);
                    require(
                            row.get("source_lot_id").equals(unit.get("lot_id")),
                            prefix + "serial " + serial + " of SKU " + sku + " is in lot " + lotNumber(a, unit)
                                    + ", not in lot " + row.get("source_lot_number") + " of this line");
                    if (!mine)
                        units.change(
                                a,
                                unit,
                                new SerialUnits.Change(
                                        "RESERVED",
                                        from,
                                        (String) unit.get("lot_id"),
                                        transferId,
                                        "TRANSFER_RESERVED",
                                        number,
                                        "TRANSFER",
                                        transferId,
                                        ""));
                    s.db().update(
                                    "INSERT INTO serial_transfer_units(id,tenant_id,transfer_id,line_no,unit_id,created_by) VALUES(?,?,?,?,?,?)",
                                    id(),
                                    a.tenant(),
                                    transferId,
                                    row.get("line_no"),
                                    unit.get("id"),
                                    a.id());
                    total++;
                }
            }
            for (var unit : s.list(
                    "SELECT * FROM serial_units WHERE tenant_id=? AND reserved_transfer_id=? FOR UPDATE",
                    a.tenant(),
                    transferId)) if (!assigned.contains(str(unit, "id"))) release(a, unit, number, transferId);
            s.audit(
                    a,
                    "TRANSFER_SERIALS_ASSIGNED",
                    number,
                    total + " serial number" + (total == 1 ? "" : "s") + " assigned to transfer " + number,
                    "STOCK_TRANSFER",
                    transferId);
            return query.transfer(a, transferId);
        });
    }

    void release(Actor a, Map<String, Object> unit, String reference, String transferId) {
        units.change(
                a,
                unit,
                new SerialUnits.Change(
                        "IN_STOCK",
                        (String) unit.get("warehouse_id"),
                        (String) unit.get("lot_id"),
                        null,
                        "TRANSFER_RELEASED",
                        reference,
                        "TRANSFER",
                        transferId,
                        ""));
    }

    // ------------------------------------------------------------------ inspection, defects and scrap

    @Transactional
    public Map<String, Object> status(Actor a, String unitId, SerialCommands.Status c, String key) {
        a.allow("WAREHOUSE", "QUALITY", "SALES");
        if ("SCRAPPED".equals(c.status())) a.allow("WAREHOUSE", "QUALITY");
        return s.once(a, key, "serial-status:" + unitId, c, () -> {
            var unit = units.lock(a, unitId);
            String serial = str(unit, "serial_no");
            String from = str(unit, "status");
            String to = c.status();
            require(!from.equals(to), "Serial " + serial + " is already " + SerialQuery.statusLabel(to));
            // Putting a defective unit back in stock is a quality decision, not a sales one.
            if (from.equals("DEFECTIVE") && to.equals("IN_STOCK")) a.allow("WAREHOUSE", "QUALITY");
            boolean allowed = switch (from) {
                case "RETURNED" -> to.equals("IN_STOCK") || to.equals("DEFECTIVE");
                case "IN_STOCK" -> to.equals("DEFECTIVE") || to.equals("SCRAPPED");
                case "DEFECTIVE" -> to.equals("IN_STOCK") || to.equals("SCRAPPED");
                default -> false;
            };
            require(
                    allowed,
                    "Serial " + serial + " is " + SerialQuery.statusLabel(from) + "; it cannot become "
                            + SerialQuery.statusLabel(to) + " here");
            if (to.equals("IN_STOCK")) {
                var lot = s.one(
                        "SELECT number,status FROM lots WHERE tenant_id=? AND in_company(lots.company_id) AND id=?",
                        a.tenant(),
                        unit.get("lot_id"));
                require(
                        !"QUARANTINE".equals(lot.get("status")),
                        "Serial " + serial + " is in lot " + lot.get("number")
                                + ", which is on quality hold (quarantine): release the lot before putting the serial"
                                + " back in stock");
                require(
                        !"REJECTED".equals(lot.get("status")),
                        "Serial " + serial + " is in lot " + lot.get("number")
                                + ", which is rejected: it cannot go back in stock");
            }
            String note = c.note().strip();
            units.change(
                    a,
                    unit,
                    new SerialUnits.Change(
                            to,
                            (String) unit.get("warehouse_id"),
                            (String) unit.get("lot_id"),
                            null,
                            "STATUS_CHANGED",
                            serial,
                            null,
                            null,
                            note));
            String sku = str(
                    s.one("SELECT sku FROM items WHERE tenant_id=? AND id=?", a.tenant(), unit.get("item_id")), "sku");
            s.audit(
                    a,
                    "SERIAL_STATUS_CHANGED",
                    serial,
                    "SKU " + sku + " serial " + serial + ": " + SerialQuery.statusLabel(from) + " → "
                            + SerialQuery.statusLabel(to) + " · " + note,
                    "SERIAL_UNIT",
                    unitId);
            return query.unitRow(a, unitId);
        });
    }

    // ------------------------------------------------------------------ warranty

    @Transactional
    public Map<String, Object> warrantyCustomer(
            Actor a, String warrantyId, SerialCommands.WarrantyCustomer c, String key) {
        a.allow("SALES", "CASHIER");
        return s.once(a, key, "warranty-customer:" + warrantyId, c, () -> {
            var w = s.one(
                    "SELECT * FROM warranty_registrations WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    warrantyId);
            require("ACTIVE".equals(w.get("status")), "This warranty registration is void");
            if (a.role().equals("CASHIER")) {
                var sale = s.one("""
                        SELECT ps.cashier_id FROM serial_sales ss JOIN pos_sales ps ON ps.tenant_id=ss.tenant_id AND ps.id=ss.pos_sale_id
                        WHERE ss.tenant_id=? AND ss.id=?""", a.tenant(), w.get("serial_sale_id"));
                if (!a.id().equals(sale.get("cashier_id")))
                    throw new AccessDeniedException(
                            "A cashier registers warranty customers only on their own receipts");
            }
            String customerId = blank(c.customerId()) ? null : c.customerId().strip();
            String name = blank(c.customerName()) ? null : c.customerName().strip();
            String phone = blank(c.customerPhone()) ? null : c.customerPhone().strip();
            require(customerId != null || name != null, "Choose a customer or enter the customer's name");
            if (customerId != null) {
                var p = s.one("SELECT * FROM partners WHERE tenant_id=? AND id=?", a.tenant(), customerId);
                require("CUSTOMER".equals(p.get("type")), p.get("name") + " is not a customer");
                if (name == null) name = str(p, "name");
            }
            require(
                    !Objects.equals(customerId, w.get("customer_id"))
                            || !Objects.equals(name, w.get("customer_name"))
                            || !Objects.equals(phone, w.get("customer_phone")),
                    "The warranty already has this customer");
            s.db().update(
                            "UPDATE warranty_registrations SET customer_id=?,customer_name=?,customer_phone=? WHERE tenant_id=? AND id=?",
                            customerId,
                            name,
                            phone,
                            a.tenant(),
                            warrantyId);
            var unit = units.lock(a, str(w, "unit_id"));
            units.touch(a, unit, "WARRANTY_CUSTOMER_LINKED", str(unit, "serial_no"), "WARRANTY", warrantyId, name);
            s.audit(
                    a,
                    "WARRANTY_CUSTOMER_LINKED",
                    str(unit, "serial_no"),
                    "Warranty of serial " + unit.get("serial_no") + " registered to " + name,
                    "WARRANTY_REGISTRATION",
                    warrantyId,
                    Store.values(
                            "customerId", w.get("customer_id"),
                            "customerName", w.get("customer_name"),
                            "customerPhone", w.get("customer_phone")),
                    Store.values("customerId", customerId, "customerName", name, "customerPhone", phone));
            return query.warranty(a, warrantyId);
        });
    }

    private String lotNumber(Actor a, Map<String, Object> unit) {
        return str(
                s.one(
                        "SELECT number FROM lots WHERE tenant_id=? AND in_company(lots.company_id) AND id=?",
                        a.tenant(),
                        unit.get("lot_id")),
                "number");
    }

    static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static String label(Object type) {
        return String.valueOf(type).toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
