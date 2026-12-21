-- Earlier transfers copied the lot's age but omitted expiry. Only follow posted moves whose source, destination,
-- item and warehouses agree with the lot records. A recorded destination expiry is a new anchor for its own moves.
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
)
UPDATE lots lot
SET expiry_date = inherited.expiry_date
FROM inherited_expiry inherited
WHERE lot.tenant_id = inherited.tenant_id AND lot.id = inherited.lot_id AND lot.expiry_date IS NULL;
