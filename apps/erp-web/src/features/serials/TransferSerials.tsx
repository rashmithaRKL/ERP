import { useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ScanBarcode } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Table } from '../../components';
import { fmt, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { useInventoryCommand } from '../inventory/api';
import { checkUnit, SERIAL_ROLES, useTransferSerials } from './api';
import type { TransferSerials as Assignment } from './api';
import { SerialEntryDialog } from './SerialEntryDialog';
import { expectedCount } from './serials';
import './serials.css';

type Line = Assignment['lines'][number];

/** The serial-tracked lines of a transfer (the read lists every line; untracked ones never carry serials). */
export function trackedLines(lines: Line[]): Line[] {
  return lines.filter((l) => l.serial_tracked);
}

/** Tracked lines still short of serials (posting refuses while any is). */
export function unassignedLines(lines: Line[]): Line[] {
  return trackedLines(lines).filter((l) => (l.serials || []).length !== expectedCount(l.quantity));
}

/**
 * V112 transfer section: the serials of each serial-tracked line (`GET|POST /serials/transfers/{id}`). While the
 * transfer is a draft, the units that move are scanned per line; posting moves them and refuses while a line is short.
 */
export function TransferSerials({
  transferId,
  status,
  fromWarehouseId,
}: {
  transferId: string;
  status: string;
  fromWarehouseId?: string;
}) {
  const { can } = useWorkspace();
  const assignment = useTransferSerials(transferId, status !== 'CANCELLED');
  const { run, busy } = useInventoryCommand();
  const [editing, setEditing] = useState<Line | null>(null);
  const [error, setError] = useState('');
  const key = useRef({ body: '', key: newRequestKey() });
  // Only tracked lines are shown and sent: the command refuses a line of an untracked item.
  const lines = trackedLines(assignment.data?.lines || []);
  if (!lines.length) return null;
  const editable = status === 'DRAFT' && can(...SERIAL_ROLES.transfer);
  const short = unassignedLines(lines);

  async function save(line: Line, serials: string[]) {
    setError('');
    const body = {
      lines: lines.map((l) => ({
        lineId: l.line_id,
        serials: l.line_id === line.line_id ? serials : l.serials || [],
      })),
    };
    const hash = JSON.stringify(body);
    if (key.current.body !== hash) key.current = { body: hash, key: newRequestKey() };
    try {
      await run(
        `/serials/transfers/${transferId}`,
        body,
        key.current.key,
        `Serials of line ${line.line_no} saved.`,
      );
      setEditing(null);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <>
      <h3>Serial numbers</h3>
      {status === 'DRAFT' && short.length > 0 && (
        <p className="serial-feedback warn" role="status">
          Scan the serials of line {short.map((l) => l.line_no).join(', ')} before posting.
        </p>
      )}
      <Table
        compact
        label="Serial numbers per line"
        pageSize={Math.max(lines.length, 1)}
        rows={lines.map((l) => ({ id: l.line_id, line: l.line_id }))}
        columns={[
          {
            label: 'Line',
            render: (r) => {
              const l = lines.find((x) => x.line_id === r.id)!;
              return (
                <div className="cell-stack">
                  <strong>
                    {l.line_no}. {text(l.sku)}
                  </strong>
                  <span>
                    {(l.serials || []).length} of {fmt(l.quantity)} serials
                  </span>
                </div>
              );
            },
          },
          {
            label: 'Serials',
            render: (r) => {
              const l = lines.find((x) => x.line_id === r.id)!;
              return l.serials?.length ? (
                <span className="serial-lines">
                  {l.serials.map((s) => (
                    <code className="chip" key={s}>
                      {s}
                    </code>
                  ))}
                </span>
              ) : (
                <span className="muted">None yet</span>
              );
            },
          },
          ...(editable
            ? [
                {
                  label: '',
                  render: (r: { id: string }) => (
                    <button
                      className="button secondary small"
                      disabled={busy}
                      onClick={() => {
                        setError('');
                        setEditing(lines.find((x) => x.line_id === r.id) || null);
                      }}
                    >
                      <ScanBarcode size={13} />
                      Scan serials
                    </button>
                  ),
                },
              ]
            : []),
        ]}
      />
      <AnimatePresence>
        {editing && (
          <SerialEntryDialog
            key={editing.line_id}
            title={`Serials of line ${editing.line_no}`}
            item={text(editing.sku)}
            quantity={editing.quantity}
            initial={editing.serials || []}
            format={editing.serial_format === 'IMEI' ? 'IMEI' : 'ANY'}
            confirmLabel="Save serials"
            pending={busy}
            error={error}
            check={(serial) =>
              checkUnit(serial, {
                itemId: editing.item_id,
                statuses: ['IN_STOCK'],
                warehouseId: fromWarehouseId,
                transferId,
              })
            }
            onConfirm={(serials) => void save(editing, serials)}
            onClose={() => setEditing(null)}
          />
        )}
      </AnimatePresence>
    </>
  );
}
