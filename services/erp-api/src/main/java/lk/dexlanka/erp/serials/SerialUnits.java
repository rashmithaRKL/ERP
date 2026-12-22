package lk.dexlanka.erp.serials;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * The one place that writes {@code serial_units} and {@code serial_unit_events}: every status or location change locks
 * the unit, updates it only from the status the caller read ({@code WHERE status=?}) and records the history event
 * whose {@code seq} is the unit's new version (the database checks both at commit). Callers run inside a command's
 * transaction.
 */
@Component
class SerialUnits {
    private final Store s;

    SerialUnits(Store s) {
        this.s = s;
    }

    /** A status/location change: the target status, warehouse, lot and reservation, and the event that records it. */
    record Change(
            String status,
            String warehouseId,
            String lotId,
            String reservedTransferId,
            String event,
            String reference,
            String sourceType,
            String sourceId,
            String note) {}

    /** The unit, locked for this transaction (404 when it is not the actor's). */
    Map<String, Object> lock(Actor a, String unitId) {
        return s.one("SELECT * FROM serial_units WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), unitId);
    }

    /** The unit of an item with this (normalised) serial, locked; null when the item has no such serial. */
    Map<String, Object> lock(Actor a, String itemId, String serial) {
        var rows = s.list(
                "SELECT * FROM serial_units WHERE tenant_id=? AND item_id=? AND serial_no=? FOR UPDATE",
                a.tenant(),
                itemId,
                serial);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * A new unit with its REGISTERED event (version and seq 1): IN_STOCK on a registered lot, or RETURNED on the
     * quarantine lot of a return without a receipt. {@code imei} follows the item's format (the database checks it).
     */
    String create(
            Actor a,
            String itemId,
            String serial,
            boolean imei,
            String status,
            String warehouseId,
            String lotId,
            String registrationId,
            String reference,
            String sourceType,
            String sourceId) {
        String unit = id();
        s.db().update("""
                        INSERT INTO serial_units(id,tenant_id,item_id,serial_no,imei,status,warehouse_id,lot_id,registration_id,created_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?)""", unit, a.tenant(), itemId, serial, imei, status, warehouseId, lotId, registrationId, a.id());
        event(a, unit, 1, "REGISTERED", null, status, warehouseId, reference, sourceType, sourceId, "");
        return unit;
    }

    /** The SKU already holding this IMEI in the workspace (IMEIs are unique across items), or null. */
    String imeiOwner(Actor a, String serial) {
        var rows = s.list("""
                SELECT i.sku FROM serial_units u JOIN items i ON i.tenant_id=u.tenant_id AND i.id=u.item_id
                WHERE u.tenant_id=? AND u.serial_no=? AND u.imei""", a.tenant(), serial);
        return rows.isEmpty() ? null : str(rows.getFirst(), "sku");
    }

    /**
     * Applies {@code c} to a unit read (and locked) in status {@code unit.status}; 409 when the unit changed since. The
     * database refuses a move outside the status machine.
     */
    void change(Actor a, Map<String, Object> unit, Change c) {
        List<Integer> version = s.db().queryForList(
                        """
                        UPDATE serial_units SET status=?,warehouse_id=?,lot_id=?,reserved_transfer_id=?
                        WHERE tenant_id=? AND id=? AND status=? RETURNING version""",
                        Integer.class,
                        c.status(),
                        c.warehouseId(),
                        c.lotId(),
                        c.reservedTransferId(),
                        a.tenant(),
                        unit.get("id"),
                        unit.get("status"));
        require(!version.isEmpty(), "Serial " + unit.get("serial_no") + " changed meanwhile; try again");
        event(
                a,
                str(unit, "id"),
                version.getFirst(),
                c.event(),
                str(unit, "status"),
                c.status(),
                c.warehouseId() != null ? c.warehouseId() : (String) unit.get("warehouse_id"),
                c.reference(),
                c.sourceType(),
                c.sourceId(),
                c.note());
    }

    /** Records an event that changes neither status nor location (the unit's version still moves on). */
    void touch(
            Actor a,
            Map<String, Object> unit,
            String event,
            String reference,
            String sourceType,
            String sourceId,
            String note) {
        change(
                a,
                unit,
                new Change(
                        str(unit, "status"),
                        (String) unit.get("warehouse_id"),
                        (String) unit.get("lot_id"),
                        (String) unit.get("reserved_transfer_id"),
                        event,
                        reference,
                        sourceType,
                        sourceId,
                        note));
    }

    private void event(
            Actor a,
            String unit,
            int seq,
            String event,
            String from,
            String to,
            String warehouseId,
            String reference,
            String sourceType,
            String sourceId,
            String note) {
        s.db().update(
                        """
                        INSERT INTO serial_unit_events(id,tenant_id,unit_id,seq,event,from_status,to_status,warehouse_id,reference,
                            source_type,source_id,note,created_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        id(),
                        a.tenant(),
                        unit,
                        seq,
                        event,
                        from,
                        to,
                        warehouseId,
                        reference == null ? "" : reference,
                        sourceType,
                        sourceId,
                        note == null ? "" : note,
                        a.id());
    }
}
