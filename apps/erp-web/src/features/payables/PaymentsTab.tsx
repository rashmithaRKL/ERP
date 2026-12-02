import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Info, Plus, Settings2 } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, money, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { METHOD_LABELS, PAYABLES, POST_ROLES, suppliersOf, usePaymentPolicy } from './api';
import { PaymentDialog } from './PaymentDialog';
import { PaymentPolicyDialog } from './PaymentPolicyDialog';
import { PaymentBadge, SupplierFilter } from './shared';

const TABS = [
  { value: 'MINE', label: 'Awaiting you' },
  { value: 'SUBMITTED', label: 'Awaiting approval' },
  { value: 'DRAFT', label: 'Drafts' },
  { value: 'POSTED', label: 'Posted' },
  { value: 'REVERSED', label: 'Reversed' },
  { value: 'CANCELLED', label: 'Cancelled' },
  { value: 'all', label: 'All' },
];

/**
 * Supplier payments (`GET /payables/payments`): status tabs (those awaiting the viewer's approval first), search and
 * supplier filter, server paging; rows open the payment drawer. Shows the SUPPLIER_PAYMENT approval policy
 * (administrators change it).
 */
export function PaymentsTab({ onOpen }: { onOpen: (id: string) => void }) {
  const { can } = useWorkspace();
  const data = useStateData();
  const finance = can(...POST_ROLES);
  const [status, setStatus] = useState(finance && num(data.payables?.awaiting_my_approval) ? 'MINE' : 'all');
  const [search, setSearch] = useState('');
  const [supplierId, setSupplierId] = useState('');
  const [creating, setCreating] = useState(false);
  const [editingPolicy, setEditingPolicy] = useState(false);
  const q = useDebounced(search);
  const paged = useCursorPage([PAYABLES, 'payments'], '/payables/payments', { status, q, supplierId }, 25);
  const counts = (paged.query.data?.counts || {}) as Record<string, number>;
  const policy = usePaymentPolicy();
  const p = policy.data;
  const tabs = finance ? TABS : TABS.filter((t) => t.value !== 'MINE');
  return (
    <>
      <Tabs
        compact
        label="Payment status"
        items={tabs.map((t) => ({
          ...t,
          count:
            t.value === 'MINE'
              ? num(counts.mine) || undefined
              : t.value === 'SUBMITTED'
                ? num(counts.submitted) || undefined
                : t.value === 'DRAFT'
                  ? num(counts.draft) || undefined
                  : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search payment, reference or run…" />
          <SupplierFilter
            suppliers={suppliersOf(data.partners, true)}
            value={supplierId}
            onChange={setSupplierId}
          />
        </div>
        {finance && (
          <div className="inv-actions">
            <button className="button primary small" onClick={() => setCreating(true)}>
              <Plus size={14} />
              New payment
            </button>
          </div>
        )}
      </div>
      {p && (
        <div className="acc-policy">
          <Info size={16} />
          <div>
            <strong>Approval policy: </strong>
            {!p.approvalRequired
              ? 'supplier payments post when they are submitted (no second approval).'
              : p.amountThreshold === null || p.amountThreshold === undefined
                ? 'every supplier payment needs a second person’s approval'
                : `payments above ${money(p.amountThreshold)} need a second person’s approval; smaller ones post when submitted`}
            {p.approvalRequired &&
              ` (${['an administrator', ...(p.approverRoles.includes('FINANCE') ? ['a finance user'] : [])].join(' or ')}, never the person who created, edited or submitted it).`}
          </div>
          {can() && (
            <button className="button secondary small" onClick={() => setEditingPolicy(true)}>
              <Settings2 size={14} />
              Change
            </button>
          )}
        </div>
      )}
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Supplier payments"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Payment',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>
                      {METHOD_LABELS[text(r.method)] ?? text(r.method)}
                      {r.reference ? ` · ${text(r.reference)}` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Supplier',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.supplier)}</span>
                    <span>
                      {r.run_number ? `Run ${text(r.run_number)}` : `${text(r.line_count)} invoices`}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Payment date',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{date(r.payment_date)}</span>
                    <span>From {text(r.settlement_account)}</span>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (r) => (
                  <div className="cell-stack">
                    <PaymentBadge status={r.status} />
                    {num(r.advance_open) > 0 && <span>{money(r.advance_open)} advance open</span>}
                  </div>
                ),
              },
              { label: 'Amount', render: (r) => <span className="acc-amount">{money(r.amount)}</span> },
            ]}
          />
        ) : (
          <Empty
            title={q || supplierId ? 'No payment matches these filters' : 'No supplier payments here'}
            body={
              status === 'MINE' || status === 'SUBMITTED'
                ? 'Nothing is waiting for approval.'
                : finance
                  ? 'Pay open invoices from an invoice, a supplier statement or a payment run.'
                  : ''
            }
          />
        )}
        <PageFooter paged={paged} label="payments" />
      </PageState>
      <AnimatePresence>
        {creating && <PaymentDialog key="new" onClose={() => setCreating(false)} onSaved={onOpen} />}
        {editingPolicy && p && (
          <PaymentPolicyDialog key="policy" policy={p} onClose={() => setEditingPolicy(false)} />
        )}
      </AnimatePresence>
    </>
  );
}
