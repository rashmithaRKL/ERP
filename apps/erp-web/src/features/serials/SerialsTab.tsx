import { useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ScanBarcode } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { fmt, labelState, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { useDebounced, useInventoryCommand, usePaged } from '../inventory/api';
import { dateTime, LoadMore, QueryState, SearchBox, WarehouseFilter } from '../inventory/shared';
import { SERIAL_ROLES, usePendingLots } from './api';
import { SerialStatusBadge } from './SerialBadges';
import { SerialDrawer } from './SerialDrawer';
import { SerialEntryDialog } from './SerialEntryDialog';
import { normalizeSerial, SERIAL_STATUSES } from './serials';
import { WarrantyLookup } from './WarrantyLookup';
import './serials.css';

/**
 * V112 (MB-6b) Inventory → Serials: warranty lookup by serial, lots of serial-tracked items still waiting for their
 * serials (register them by scanning), and every unit with search by serial prefix, status and warehouse filters.
 */
export function SerialsTab() {
  const data = useStateData();
  const { can } = useWorkspace();
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('');
  const [warehouseId, setWarehouseId] = useState('');
  const [open, setOpen] = useState<string>();
  const q = useDebounced(normalizeSerial(search));
  const { query, rows } = usePaged('serial-units', '/serials/units', {
    q,
    status,
    warehouseId,
    limit: 50,
  });
  const filtered = !!(q || status || warehouseId);
  return (
    <>
      <div className="serial-tab-top">
        <WarrantyLookup onOpen={setOpen} />
      </div>
      {can(...SERIAL_ROLES.pendingLots) && <PendingLots />}
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search serial or IMEI (starts with)…" />
          <select aria-label="Serial status" value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="">Any status</option>
            {SERIAL_STATUSES.map((s) => (
              <option key={s} value={s}>
                {labelState(s)}
              </option>
            ))}
          </select>
          <WarehouseFilter warehouses={data.warehouses} value={warehouseId} onChange={setWarehouseId} />
        </div>
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {rows.length ? (
          <>
            <Table
              rows={rows}
              compact
              label="Serial numbers"
              pageSize={Math.max(rows.length, 1)}
              onRow={(r) => setOpen(r.id)}
              columns={[
                {
                  label: 'Serial',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>
                        <code>{text(r.serial)}</code>
                      </strong>
                      <span>{text(r.sku)}</span>
                    </div>
                  ),
                },
                { label: 'Item', render: (r) => text(r.item_name) },
                { label: 'Status', render: (r) => <SerialStatusBadge value={r.status} /> },
                {
                  label: 'Location',
                  render: (r) =>
                    r.warehouse_name ? (
                      <div className="cell-stack">
                        <strong>{text(r.warehouse_name)}</strong>
                        <span>{text(r.lot_number)}</span>
                      </div>
                    ) : (
                      <span className="muted">{r.status === 'SOLD' ? 'With the customer' : '—'}</span>
                    ),
                },
                { label: 'Updated', render: (r) => dateTime(r.updated_at) },
              ]}
            />
            <LoadMore query={query} count={rows.length} />
          </>
        ) : (
          <Empty
            title={filtered ? 'No matching serials' : 'No serial numbers yet'}
            body={
              filtered
                ? 'Try another serial, status or warehouse.'
                : 'Turn on serial tracking for an item in Products, then register the serials of its received lots here.'
            }
          />
        )}
      </QueryState>
      <AnimatePresence>
        {open && <SerialDrawer key={open} id={open} onClose={() => setOpen(undefined)} />}
      </AnimatePresence>
    </>
  );
}

/** Lots of serial-tracked items with stock and no serials yet (`GET /serials/pending-lots`). */
function PendingLots() {
  const { can } = useWorkspace();
  const pending = usePendingLots(true);
  const { run, busy } = useInventoryCommand();
  const [lot, setLot] = useState<Row | null>(null);
  const [error, setError] = useState('');
  const key = useRef({ body: '', key: newRequestKey() });
  const rows = (pending.data?.items || []).map((r) => ({ ...r, id: text(r.lot_id) }));
  const mayRegister = can(...SERIAL_ROLES.register);
  if (pending.isPending || (!pending.isError && !rows.length)) return null;

  async function register(serials: string[]) {
    if (!lot) return;
    setError('');
    // A retry of the same serials reuses its key; a corrected list is a new request.
    const body = JSON.stringify([lot.lot_id, serials]);
    if (key.current.body !== body) key.current = { body, key: newRequestKey() };
    try {
      await run(
        '/serials/registrations',
        { lotId: lot.lot_id, serials },
        key.current.key,
        `${serials.length} serial${serials.length === 1 ? '' : 's'} registered on ${text(lot.lot_number)}.`,
      );
      setLot(null);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <section className="serial-pending" aria-labelledby="serial-pending-title">
      <h3 id="serial-pending-title">
        Lots awaiting serials <span className="chip">{fmt(rows.length)}</span>
      </h3>
      <p className="muted inv-small">
        Received, opening and produced lots of serial-tracked items: scan one serial per unit, best during the
        incoming inspection.
      </p>
      {pending.isError ? (
        <div className="form-error" role="alert">
          {(pending.error as Error).message}
        </div>
      ) : (
        <Table
          rows={rows}
          compact
          label="Lots awaiting serials"
          pageSize={8}
          columns={[
            {
              label: 'Lot',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.lot_number)}</strong>
                  <span>{labelState(text(r.source_type))}</span>
                </div>
              ),
            },
            {
              label: 'Item',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.item_name)}</strong>
                  <span>{text(r.sku)}</span>
                </div>
              ),
            },
            { label: 'Warehouse', render: (r) => text(r.warehouse_name) },
            { label: 'On hand', render: (r) => fmt(r.quantity) },
            { label: 'Without serials', render: (r) => fmt(r.unregistered ?? r.quantity) },
            ...(mayRegister
              ? [
                  {
                    label: '',
                    render: (r: Row) => (
                      <button
                        className="button secondary small"
                        disabled={busy}
                        onClick={() => {
                          setError('');
                          setLot(r);
                        }}
                      >
                        <ScanBarcode size={13} />
                        Register serials
                      </button>
                    ),
                  },
                ]
              : []),
          ]}
        />
      )}
      <AnimatePresence>
        {lot && (
          <SerialEntryDialog
            key={text(lot.lot_id)}
            title={`Register serials of ${text(lot.lot_number)}`}
            item={`${text(lot.sku)} · ${text(lot.item_name)}`}
            quantity={text(lot.unregistered ?? lot.quantity)}
            upTo
            format={lot.serial_format === 'IMEI' ? 'IMEI' : 'ANY'}
            confirmLabel="Register serials"
            pending={busy}
            error={error}
            onConfirm={(serials) => void register(serials)}
            onClose={() => setLot(null)}
          />
        )}
      </AnimatePresence>
    </section>
  );
}
