import { useState } from 'react';
import { Empty, Table } from '../../components';
import type { Column } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { RECEIVABLES } from './api';
import { Amount } from './shared';

/** The ageing buckets of `GET /receivables/customers`, in display order. */
export const BUCKETS: [string, string][] = [
  ['not_due', 'Current'],
  ['days_1_30', '1–30 days'],
  ['days_31_60', '31–60 days'],
  ['days_61_90', '61–90 days'],
  ['days_over_90', 'Over 90 days'],
];

/**
 * Customer balances and ageing as of a date (`GET /receivables/customers`): open invoice amounts by days past due,
 * unapplied advances, the balance and the delivered-but-not-invoiced value, with totals over every customer. Rows open
 * the customer's statement.
 */
export function BalancesTab({ onOpen }: { onOpen: (customerId: string) => void }) {
  const [asOf, setAsOf] = useState(today());
  const [search, setSearch] = useState('');
  const [all, setAll] = useState(false);
  const q = useDebounced(search);
  const paged = useCursorPage(
    [RECEIVABLES, 'ageing'],
    '/receivables/customers',
    { asOf: asOf || today(), q, all: all ? 'true' : undefined },
    100,
  );
  const totals = (paged.query.data?.totals || {}) as Record<string, unknown>;
  const rows: Row[] = paged.rows.map((r) => ({ ...r, id: text(r.customer_id) }));
  const columns: Column[] = [
    {
      label: 'Customer',
      render: (r) => (
        <div className="cell-stack">
          <strong>{text(r.customer)}</strong>
          <span>
            Net {text(r.payment_days)} days
            {r.credit_limit != null ? ` · limit ${money(r.credit_limit)}` : ''}
            {r.active === false ? ' · inactive' : ''}
          </span>
        </div>
      ),
    },
    ...BUCKETS.map(([key, label]) => ({
      label,
      render: (r: Row) => (
        <span className={`acc-amount ${key !== 'not_due' && num(r[key]) > 0 ? 'rcv-overdue' : ''}`}>
          {num(r[key]) ? money(r[key]) : '—'}
        </span>
      ),
    })),
    { label: 'Unapplied', render: (r) => <Amount value={num(r.unapplied) ? -num(r.unapplied) : 0} /> },
    {
      label: 'Balance',
      render: (r) => (
        <span
          className={`acc-amount ${r.credit_limit != null && num(r.balance) + num(r.uninvoiced) > num(r.credit_limit) ? 'rcv-overdue' : ''}`}
        >
          <strong>{money(r.balance)}</strong>
        </span>
      ),
    },
    {
      label: 'Not invoiced',
      render: (r) => (
        <div className="cell-stack rcv-right">
          <Amount value={r.uninvoiced} />
          {num(r.uninvoiced_deliveries) > 0 && (
            <span>
              {fmt(r.uninvoiced_deliveries)} {num(r.uninvoiced_deliveries) === 1 ? 'delivery' : 'deliveries'}
            </span>
          )}
        </div>
      ),
    },
  ];
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search customer…" />
          <label className="inv-date">
            As of
            <input
              type="date"
              required
              value={asOf}
              max={today()}
              onChange={(e) => setAsOf(e.target.value)}
            />
          </label>
          <label className="inv-check">
            <input type="checkbox" checked={all} onChange={(e) => setAll(e.target.checked)} />
            Include customers with nothing open
          </label>
        </div>
      </div>
      <PageState paged={paged}>
        {rows.length ? (
          <>
            <Table
              rows={rows}
              compact
              label={`Customer ageing as of ${date(asOf)}`}
              pageSize={Math.max(rows.length, 1)}
              onRow={(r) => onOpen(r.id)}
              columns={columns}
            />
            <div className="acc-tb-totals rcv-ageing-totals" aria-label="Ageing totals">
              {BUCKETS.map(([key, label]) => (
                <div key={key}>
                  <span>{label}</span>
                  <strong className={key !== 'not_due' && num(totals[key]) > 0 ? 'rcv-overdue' : undefined}>
                    {money(totals[key])}
                  </strong>
                </div>
              ))}
              <div>
                <span>Unapplied advances</span>
                <strong>{money(totals.unapplied)}</strong>
              </div>
              <div>
                <span>Balance ({fmt(totals.customers)} customers)</span>
                <strong>{money(totals.balance)}</strong>
              </div>
              <div>
                <span>Delivered, not invoiced</span>
                <strong>{money(totals.uninvoiced)}</strong>
              </div>
            </div>
          </>
        ) : (
          <Empty
            title={q ? 'No customer matches this search' : 'Nothing is owed'}
            body={`No customer has an open invoice, advance or uninvoiced delivery as of ${date(asOf)}.`}
          />
        )}
        <PageFooter paged={paged} label="customers" />
      </PageState>
    </>
  );
}
