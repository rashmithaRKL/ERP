import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Check, Pencil, RefreshCw, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { shows } from '../../lib/rows';
import { dateTime, QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { ReasonDialog } from '../receivables/ReasonDialog';
import { ACTORS, OVERHEAD_BASIS, PRICE_SOURCE, useCostingCommand, useStandard } from './api';
import { StandardBadge } from './shared';
import { StandardDialog } from './StandardDialog';
import './costing.css';

/** Per-unit amounts carry up to 12 decimals; show 4 (at least 2). */
const unit = (value: unknown) => `Rs. ${fmt(value, 4)}`;

/**
 * One standard cost version (`GET /costing/standards/{id}`): per-unit material, labour/machine and overhead, the
 * breakdown stored with it (each component's quantity and price source, each operation's minutes, rate and overhead),
 * warnings and the item's other versions. Drafts can be recomputed, edited, approved or cancelled.
 */
export function StandardDrawer({
  id,
  onClose,
  onOpen,
}: {
  id: string;
  onClose: () => void;
  onOpen: (id: string) => void;
}) {
  const { can, notify } = useWorkspace();
  const query = useStandard(id);
  const { run, busy } = useCostingCommand();
  const [editing, setEditing] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [error, setError] = useState('');
  const v = query.data;
  const draft = v?.status === 'DRAFT';
  const act = can(...ACTORS);

  async function command(path: string, body: unknown, success: string) {
    setError('');
    try {
      await run(`/costing/standards/${id}${path}`, body, success);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  function recompute() {
    if (!v) return;
    const manufactured = v.kind === 'MANUFACTURED';
    void command(
      '',
      {
        itemId: v.item_id,
        kind: v.kind,
        effectiveFrom: v.effective_from,
        bomId: manufactured ? v.bom_id : null,
        routingId: manufactured ? v.routing_id : null,
        lotSize: manufactured ? v.lot_size : null,
        scrapPct: manufactured ? v.scrap_pct : null,
        priceSource: manufactured ? null : v.price_source,
        unitCost: !manufactured && v.price_source === 'MANUAL' ? v.unit_cost : null,
        notes: text(v.notes),
      },
      'Draft recomputed with the current prices and rates.',
    );
  }

  const materials = (v?.lines ?? []).filter((l) => l.element === 'MATERIAL');
  const operations = (v?.lines ?? []).filter((l) => l.element !== 'MATERIAL');
  // EP-1a: the API sends the standard's amounts only to the cost roles; others see its structure and dates.
  const amounts = v ? shows(v as unknown as Row, 'unit_cost') : false;
  return (
    <Overlay
      title={v ? `${text(v.number)} · ${text(v.sku)}` : 'Standard cost'}
      subtitle="Standard cost per good unit. The breakdown is stored with the version and kept once approved."
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {v && (
          <>
            <div className="drawer-body cst-drawer">
              <div className="detail-product">
                <div>
                  <h2>{text(v.item_name)}</h2>
                  <p>
                    {v.kind === 'MANUFACTURED' ? 'Manufactured' : 'Purchased'} · effective from{' '}
                    {date(v.effective_from)} · drafted by {text(v.created_by_name)} {dateTime(v.created_at)}
                  </p>
                </div>
                <StandardBadge status={v.status} />
              </div>
              {v.status === 'SUPERSEDED' && (
                <p className="cst-note">
                  Superseded by {text(v.superseded_by_number)} on {dateTime(v.superseded_at)}; still used for
                  orders that started between its effective date and the next version&apos;s.
                </p>
              )}
              {amounts ? (
                <div className="detail-stats">
                  <div>
                    <span>Unit cost</span>
                    <strong>{unit(v.unit_cost)}</strong>
                  </div>
                  <div>
                    <span>Material</span>
                    <strong>{unit(v.material_cost)}</strong>
                  </div>
                  <div>
                    <span>Labour & machine</span>
                    <strong>{unit(v.labour_cost)}</strong>
                  </div>
                  <div>
                    <span>Overhead</span>
                    <strong>{unit(v.overhead_cost)}</strong>
                  </div>
                </div>
              ) : (
                <p className="cst-note">Cost amounts are shown to finance and planning roles.</p>
              )}
              {v.warnings.length > 0 && (
                <div className="inv-warning" role="note">
                  <div>
                    <strong>Check before approving</strong>
                    <ul>
                      {v.warnings.map((w) => (
                        <li key={w}>{w}</li>
                      ))}
                    </ul>
                  </div>
                </div>
              )}
              <Facts
                items={
                  v.kind === 'MANUFACTURED'
                    ? [
                        ['BOM revision', text(v.bom_revision)],
                        ['Routing', v.routing_revision ? text(v.routing_revision) : 'none (material only)'],
                        ['Standard lot', `${fmt(v.lot_size)} ${text(v.uom)}`],
                        ['Expected scrap', `${fmt(v.scrap_pct, 2)} %`],
                        [
                          'Approved',
                          v.approved_at ? `${text(v.approved_by_name)} · ${dateTime(v.approved_at)}` : '',
                        ],
                        ['Notes', text(v.notes)],
                      ]
                    : [
                        ['Price source', PRICE_SOURCE[text(v.price_source)] ?? text(v.price_source)],
                        ['Item master standard', amounts ? money(v.item_standard_cost) : ''],
                        [
                          'Approved',
                          v.approved_at ? `${text(v.approved_by_name)} · ${dateTime(v.approved_at)}` : '',
                        ],
                        ['Notes', text(v.notes)],
                      ]
                }
              />
              {materials.length > 0 && (
                <>
                  <h3>Materials per good unit</h3>
                  <Table
                    label="Standard material lines"
                    compact
                    pageSize={Math.max(materials.length, 1)}
                    rows={materials}
                    columns={[
                      {
                        label: 'Component',
                        render: (l: Row) => (
                          <span className="cell-stack">
                            <strong>{text(l.sku)}</strong>
                            <small>{text(l.item_name)}</small>
                          </span>
                        ),
                      },
                      { label: 'Quantity', render: (l: Row) => `${fmt(l.quantity, 6)} ${text(l.uom)}` },
                      {
                        label: 'Price',
                        render: (l: Row) => (
                          <span className="cell-stack">
                            {amounts && <span>{unit(l.price)}</span>}
                            <small>
                              {PRICE_SOURCE[text(l.price_source)] ?? text(l.price_source)}
                              {l.source_number ? ` ${text(l.source_number)}` : ''}
                            </small>
                          </span>
                        ),
                      },
                      ...(amounts ? [{ label: 'Per unit', render: (l: Row) => unit(l.cost_per_unit) }] : []),
                    ]}
                  />
                </>
              )}
              {operations.length > 0 && (
                <>
                  <h3>Operations per good unit</h3>
                  <Table
                    label="Standard operation lines"
                    compact
                    pageSize={Math.max(operations.length, 1)}
                    rows={operations}
                    columns={[
                      {
                        label: 'Operation',
                        render: (l: Row) => (
                          <span className="cell-stack">
                            <strong>
                              {text(l.operation_seq)} {text(l.operation_name)}
                            </strong>
                            <small>
                              {l.element === 'SETUP' ? 'Setup' : 'Run'} · {text(l.machine_code)}
                            </small>
                          </span>
                        ),
                      },
                      {
                        label: 'Minutes',
                        render: (l: Row) =>
                          l.element === 'SETUP'
                            ? `${fmt(l.minutes, 2)} per lot`
                            : `${fmt(l.minutes, 4)} per unit`,
                      },
                      ...(amounts
                        ? [
                            {
                              label: 'Rate',
                              render: (l: Row) => (
                                <span className="cell-stack">
                                  <span>{money(l.rate)}/h</span>
                                  <small>
                                    {num(l.overhead_per_hour)
                                      ? `+ ${money(l.overhead_per_hour)}/h overhead`
                                      : OVERHEAD_BASIS.NONE}
                                  </small>
                                </span>
                              ),
                            },
                            { label: 'Labour', render: (l: Row) => unit(l.cost_per_unit) },
                            { label: 'Overhead', render: (l: Row) => unit(l.overhead_per_unit) },
                          ]
                        : []),
                    ]}
                  />
                </>
              )}
              <h3>Versions of {text(v.sku)}</h3>
              <ul className="cst-history">
                {v.history.map((h) => (
                  <li key={h.id}>
                    <button
                      type="button"
                      className="rcv-link"
                      disabled={h.id === v.id}
                      onClick={() => onOpen(h.id)}
                    >
                      {text(h.number)}
                    </button>
                    <StandardBadge status={h.status} />
                    <span>
                      {amounts ? `${unit(h.unit_cost)} ` : ''}from {date(h.effective_from)}
                    </span>
                  </li>
                ))}
              </ul>
              {error && (
                <div className="form-error" role="alert">
                  {error}
                </div>
              )}
            </div>
            {draft && act && (
              <div className="dialog-footer detail-footer">
                <button className="button secondary" disabled={busy} onClick={() => setCancelling(true)}>
                  <X size={15} />
                  Cancel draft
                </button>
                <button className="button secondary" disabled={busy} onClick={() => setEditing(true)}>
                  <Pencil size={15} />
                  Edit
                </button>
                <button className="button secondary" disabled={busy} onClick={recompute}>
                  <RefreshCw size={15} />
                  Recompute
                </button>
                <button
                  className="button primary"
                  disabled={busy}
                  onClick={() => void command('/approve', {}, `${text(v.number)} approved and in effect.`)}
                >
                  <Check size={15} />
                  Approve
                </button>
              </div>
            )}
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {editing && v && (
          <StandardDialog key="edit" draft={v} onClose={() => setEditing(false)} onSaved={() => undefined} />
        )}
        {cancelling && v && (
          <ReasonDialog
            key="cancel"
            title={`Cancel ${text(v.number)}`}
            subtitle="The draft is kept as cancelled for the record and can no longer be approved."
            submit="Cancel draft"
            hint="At least 5 characters. Kept with the version and in the audit trail."
            onClose={() => setCancelling(false)}
            run={async ({ reason }, key) => {
              await run(`/costing/standards/${id}/cancel`, { reason }, undefined, key);
              notify(`${text(v.number)} cancelled.`);
            }}
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
