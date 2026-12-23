import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useQueryClient } from '@tanstack/react-query';
import { Barcode, Pencil } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Table } from '../../components';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { usePaged } from '../inventory/api';
import { dateTime, LoadMore, QueryState } from '../inventory/shared';
import { SERIAL_ROLES } from './api';
import { editSerialSettings, trackingBlocker } from './forms';
import { SerialStatusBadge } from './SerialBadges';
import { SerialDrawer } from './SerialDrawer';
import './serials.css';

/** V112 item drawer section: the item's serial tracking and warranty terms, and its registered units. */
export function ItemSerialsSection({ item }: { item: Row }) {
  const workspace = useWorkspace();
  const qc = useQueryClient();
  const [open, setOpen] = useState<string>();
  const tracked = item.serial_tracked === true;
  const blocker = trackingBlocker(item);
  const { query, rows } = usePaged('serial-units', '/serials/units', { itemId: item.id, limit: 50 }, tracked);
  const editable = workspace.can(...SERIAL_ROLES.settings) && (tracked || !blocker);
  return (
    <>
      <div className="drawer-section">
        <h3>
          <span>Serials & warranty</span>
          {editable && (
            <button
              className="button secondary small"
              onClick={() => editSerialSettings(workspace, item, qc)}
            >
              <Pencil size={13} />
              Edit
            </button>
          )}
        </h3>
        <div className="serial-warranty">
          <div>
            <span>Serial tracking</span>
            <strong>{tracked ? 'One serial per unit' : 'Off'}</strong>
          </div>
          <div>
            <span>Serial format</span>
            <strong>{item.serial_format === 'IMEI' ? 'IMEI (15 digits)' : 'Any serial'}</strong>
          </div>
          <div>
            <span>Warranty</span>
            <strong>
              {item.warranty_months
                ? `${text(item.warranty_months)} months · ${item.warranty_type === 'MANUFACTURER' ? 'manufacturer' : 'seller'}`
                : 'None'}
            </strong>
          </div>
        </div>
        {!tracked && blocker && <p className="muted inv-small">{blocker}</p>}
      </div>
      {tracked && (
        <div className="drawer-section">
          <h3>
            <span>
              <Barcode size={14} aria-hidden="true" /> Registered units
            </span>
          </h3>
          <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
            {rows.length ? (
              <>
                <Table
                  compact
                  label={`Serial numbers of ${text(item.sku)}`}
                  pageSize={Math.max(rows.length, 1)}
                  rows={rows}
                  onRow={(r) => setOpen(r.id)}
                  columns={[
                    { label: 'Serial', render: (r) => <code>{text(r.serial)}</code> },
                    { label: 'Status', render: (r) => <SerialStatusBadge value={r.status} /> },
                    {
                      label: 'Location',
                      render: (r) => text(r.warehouse_name) || (r.status === 'SOLD' ? 'Sold' : '—'),
                    },
                    { label: 'Updated', render: (r) => dateTime(r.updated_at) },
                  ]}
                />
                <LoadMore query={query} count={rows.length} />
              </>
            ) : (
              <p className="muted inv-small">
                No serials registered yet. Register the serials of received lots in Inventory → Serials.
              </p>
            )}
          </QueryState>
        </div>
      )}
      <AnimatePresence>
        {open && <SerialDrawer key={open} id={open} onClose={() => setOpen(undefined)} />}
      </AnimatePresence>
    </>
  );
}
