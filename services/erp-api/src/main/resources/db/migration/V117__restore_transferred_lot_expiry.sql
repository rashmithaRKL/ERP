-- V117: restore the expiry date that earlier warehouse transfers dropped (Bakery POS inventory).
--
-- Those transfers kept the lot's age but not its expiry date, so an expired lot could be sold again from the
-- destination warehouse. Only posted moves whose source, destination, item and warehouses agree with the lot records
-- are followed, hop by hop (also through later transfers of a lot that had already lost its date). A recorded
-- destination date is kept and anchors its own onward moves. Only lots.expiry_date changes: quantities, values,
-- reservations, serial units and journals stay as posted. One audit event per workspace records the dated lots.

SET LOCAL lock_timeout = '30s';

WITH RECURSIVE missing_expiry_moves AS MATERIALIZED (
    SELECT line.tenant_id, line.source_lot_id, line.destination_lot_id, source.expiry_date AS source_expiry
    FROM stock_transfer_lines line
    JOIN stock_transfers transfer
      ON transfer.tenant_id = line.tenant_id AND transfer.id = line.transfer_id AND transfer.status = 'POSTED'
    JOIN lots source
      ON source.tenant_id = line.tenant_id AND source.id = line.source_lot_id
     AND source.item_id = line.item_id AND source.warehouse_id = transfer.from_warehouse_id
    JOIN lots destination
      ON destination.tenant_id = line.tenant_id AND destination.id = line.destination_lot_id
     AND destination.item_id = line.item_id AND destination.warehouse_id = transfer.to_warehouse_id
     AND destination.source_type = 'TRANSFER' AND destination.source_id = source.id
    WHERE destination.expiry_date IS NULL
), inherited_expiry (tenant_id, lot_id, expiry_date) AS (
    SELECT move.tenant_id, move.destination_lot_id, move.source_expiry
    FROM missing_expiry_moves move
    WHERE move.source_expiry IS NOT NULL
    UNION
    SELECT move.tenant_id, move.destination_lot_id, inherited.expiry_date
    FROM inherited_expiry inherited
    JOIN missing_expiry_moves move
      ON move.tenant_id = inherited.tenant_id AND move.source_lot_id = inherited.lot_id
), restored AS (
    UPDATE lots lot
    SET expiry_date = inherited.expiry_date
    FROM inherited_expiry inherited
    WHERE lot.tenant_id = inherited.tenant_id AND lot.id = inherited.lot_id AND lot.expiry_date IS NULL
    RETURNING lot.tenant_id, lot.number, lot.expiry_date
), ranked AS (
    SELECT tenant_id, number, expiry_date,
           expiry_date < (now() AT TIME ZONE 'Asia/Colombo')::date AS expired,
           row_number() OVER (PARTITION BY tenant_id ORDER BY expiry_date, number) AS position
    FROM restored
)
INSERT INTO audit_events(id, tenant_id, actor, action, reference, detail, entity_type)
SELECT gen_random_uuid()::text, tenant_id, 'System', 'LOT_EXPIRY_RESTORED', 'V117',
       COUNT(*) || ' transferred lot(s) got the expiry date of their source lot; '
       || COUNT(*) FILTER (WHERE expired) || ' already past it: '
       || string_agg(number || ' (' || to_char(expiry_date, 'YYYY-MM-DD') || ')', ', ' ORDER BY position)
              FILTER (WHERE position <= 20)
       || CASE WHEN COUNT(*) > 20 THEN ' and ' || (COUNT(*) - 20) || ' more' ELSE '' END,
       'LOT'
FROM ranked
GROUP BY tenant_id;
