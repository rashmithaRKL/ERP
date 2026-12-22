import { useQueryClient } from '@tanstack/react-query';
import { ClipboardCheck, UserRound } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, humanizeText, labelState, text } from '../../lib/format';
import { dateTime, QueryState } from '../inventory/shared';
import { SERIAL_ROLES, useUnitDetail } from './api';
import { changeUnitStatus, linkWarrantyCustomer } from './forms';
import { CoverageBadge, SerialStatusBadge } from './SerialBadges';
import { customerHidden, statusMoves } from './serials';
import './serials.css';

const EVENT_LABELS: Record<string, string> = {
  REGISTERED: 'Registered',
  TRANSFER_RESERVED: 'Reserved for a transfer',
  TRANSFER_RELEASED: 'Released from a transfer',
  TRANSFERRED: 'Transferred',
  SOLD: 'Sold',
  SALE_VOIDED: 'Sale voided',
  RETURNED: 'Returned',
  STATUS_CHANGED: 'Status changed',
  WARRANTY_CUSTOMER_LINKED: 'Warranty customer linked',
};

/** V112 serial unit: where it is, its history (events, sales) and warranties, with inspection and warranty actions. */
export function SerialDrawer({ id, onClose }: { id: string; onClose: () => void }) {
  const workspace = useWorkspace();
  const { can } = workspace;
  const qc = useQueryClient();
  const detail = useUnitDetail(id);
  const unit = detail.data;
  const mayScrap = can(...SERIAL_ROLES.scrap);
  const moves =
    unit && can(...SERIAL_ROLES.status) ? statusMoves(text(unit.status), { scrap: mayScrap }) : [];
  return (
    <Overlay
      title={text(unit?.serial) || 'Serial number'}
      subtitle="Serial unit · location, history and warranty"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {unit && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>
                    <code>{text(unit.serial)}</code>
                  </h2>
                  <p>
                    {text(unit.sku)} · {text(unit.item_name)}
                  </p>
                </div>
                <SerialStatusBadge value={unit.status} />
              </div>
              <div className="detail-stats">
                <div>
                  <span>Location</span>
                  <strong className="inv-stat-text">
                    {text(unit.warehouse_name) || (unit.status === 'SOLD' ? 'With the customer' : '—')}
                  </strong>
                </div>
                <div>
                  <span>Lot</span>
                  <strong className="inv-stat-text">{text(unit.lot_number) || '—'}</strong>
                </div>
                <div>
                  <span>Registered</span>
                  <strong className="inv-stat-text">{dateTime(unit.created_at)}</strong>
                </div>
                <div>
                  <span>Last change</span>
                  <strong className="inv-stat-text">{dateTime(unit.updated_at)}</strong>
                </div>
              </div>
              {unit.status === 'RETURNED' && (
                <p className="lock-note">
                  <ClipboardCheck size={14} />
                  <span>Returned by a customer: inspect it, then mark it in stock or defective.</span>
                </p>
              )}
              <h3>Warranty</h3>
              {unit.warranties.length ? (
                <Table
                  compact
                  pageSize={Math.max(unit.warranties.length, 1)}
                  rows={unit.warranties}
                  columns={[
                    { label: 'Coverage', render: (w) => <CoverageBadge row={w} /> },
                    {
                      label: 'Period',
                      render: (w) => (
                        <div className="cell-stack">
                          <strong>
                            {date(w.starts_on)} – {date(w.ends_on)}
                          </strong>
                          <span>
                            {text(w.months)} months ·{' '}
                            {w.warranty_type === 'MANUFACTURER' ? 'manufacturer' : 'seller'}
                          </span>
                        </div>
                      ),
                    },
                    {
                      label: 'Customer',
                      render: (w) => (
                        <div className="cell-stack">
                          <strong>
                            {customerHidden(w)
                              ? 'Not shown to your role'
                              : text(w.customer_name) || 'Walk-in, not linked'}
                          </strong>
                          {w.customer_phone && <span>{text(w.customer_phone)}</span>}
                        </div>
                      ),
                    },
                    { label: 'Receipt', render: (w) => text(w.sale_number) || '—' },
                    ...(can(...SERIAL_ROLES.warrantyCustomer)
                      ? [
                          {
                            label: '',
                            render: (w: Row) =>
                              w.status === 'ACTIVE' &&
                              !customerHidden(w) && (
                                <button
                                  className="button secondary small"
                                  onClick={() => linkWarrantyCustomer(workspace, w, qc)}
                                >
                                  <UserRound size={13} />
                                  {w.customer_name ? 'Change customer' : 'Link customer'}
                                </button>
                              ),
                          },
                        ]
                      : []),
                  ]}
                />
              ) : (
                <p className="muted inv-small">No warranty registered for this unit.</p>
              )}
              {unit.sales.length > 0 && (
                <>
                  <h3>Sales</h3>
                  <Table
                    compact
                    pageSize={Math.max(unit.sales.length, 1)}
                    rows={unit.sales}
                    columns={[
                      { label: 'Receipt', render: (s) => text(s.sale_number) },
                      { label: 'Sold', render: (s) => date(s.sold_on) },
                      {
                        label: 'Customer',
                        render: (s) =>
                          customerHidden(s) ? 'Not shown to your role' : text(s.customer_name) || 'Walk-in',
                      },
                      {
                        label: 'Ended',
                        render: (s) =>
                          s.ended_at ? `${labelState(text(s.end_reason))} · ${dateTime(s.ended_at)}` : 'Open',
                      },
                    ]}
                  />
                </>
              )}
              <h3>History</h3>
              {unit.events.length ? (
                <div className="activity-feed">
                  {unit.events.map((e) => (
                    <div key={text(e.seq)}>
                      <span className="activity-dot" />
                      <div>
                        <strong>{EVENT_LABELS[text(e.event)] || labelState(text(e.event))}</strong>
                        <p>
                          {[
                            e.from_status && e.to_status
                              ? `${labelState(text(e.from_status))} → ${labelState(text(e.to_status))}`
                              : e.to_status
                                ? labelState(text(e.to_status))
                                : '',
                            text(e.warehouse_name),
                            text(e.reference),
                            e.note ? humanizeText(e.note) : '',
                          ]
                            .filter(Boolean)
                            .join(' · ')}
                        </p>
                        <small>
                          {text(e.actor_name) || 'System'} · {dateTime(e.created_at)}
                        </small>
                      </div>
                    </div>
                  ))}
                </div>
              ) : (
                <p className="muted inv-small">No history recorded yet.</p>
              )}
            </div>
            {moves.length > 0 && (
              <div className="dialog-footer detail-footer">
                <span className="grow" />
                <button
                  className="button primary"
                  onClick={() => changeUnitStatus(workspace, unit, mayScrap, qc)}
                >
                  <ClipboardCheck size={15} />
                  {unit.status === 'RETURNED' ? 'Inspect' : 'Change status'}
                </button>
              </div>
            )}
          </>
        )}
      </QueryState>
    </Overlay>
  );
}
