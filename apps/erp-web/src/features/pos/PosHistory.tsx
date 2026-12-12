import { useDeferredValue, useState } from 'react';
import type { ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Search } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { posMoney } from './money';
import { printHtml } from '../receivables/statement';
import { MANAGERS, OVERRIDE_LABELS, POS, qs, usePosRefresh } from './api';
import type { Rec, Receipt, ReturnReceipt, SessionReport } from './api';
import { receiptHtml, returnReceiptHtml } from './receipt';
import { Money, ReasonDialog, StatusBadge, Variance } from './shared';

type History = 'sessions' | 'sales' | 'returns';
type ListResult = { items: Row[]; next: string };
type Column = [label: string, key: string, render?: (row: Rec) => ReactNode];
const moneyColumn = (label: string, key: string): Column => [label, key, (row) => <Money value={row[key]} />];

export function PosTable({
  rows,
  columns,
  onOpen,
}: {
  rows: Rec[];
  columns: Column[];
  onOpen?: (id: string) => void;
}) {
  if (!rows.length) return <p className="pos-muted">No records found.</p>;
  return (
    <div className="table-wrap">
      <table className="table">
        <thead>
          <tr>
            {columns.map(([label, key]) => (
              <th key={key} scope="col">
                {label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row, index) => (
            <tr key={text(row.id) || index}>
              {columns.map(([, key, render], column) => (
                <td key={key}>
                  {column === 0 && onOpen ? (
                    <button
                      type="button"
                      className="button secondary small"
                      onClick={() => onOpen(text(row.id))}
                    >
                      {text(row[key])}
                    </button>
                  ) : (
                    (render?.(row) ?? text(row[key]))
                  )}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

const columns: Record<History, Column[]> = {
  sessions: [
    ['Session', 'number'],
    ['Business date', 'business_date'],
    ['Register', 'register_code'],
    ['Cashier', 'cashier'],
    ['Status', 'status', (row) => <StatusBadge value={row.status} kind="session" />],
    ['Over / short', 'variance', (row) => <Variance value={row.variance} />],
  ],
  sales: [
    ['Receipt', 'number'],
    ['Business date', 'business_date'],
    ['Register', 'register_code'],
    ['Customer', 'customer_name'],
    ['Status', 'status', (row) => <StatusBadge value={row.status} kind="sale" />],
    moneyColumn('Total', 'total_amount'),
  ],
  returns: [
    ['Return', 'number'],
    ['Business date', 'business_date'],
    ['Register', 'register_code'],
    ['Reason', 'reason'],
    moneyColumn('Total', 'total_amount'),
  ],
};

export function PosHistory({ kind, registerId }: { kind: History; registerId?: string }) {
  const [filter, setFilter] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState('');
  const search = useDeferredValue(filter.trim());
  const canSearch = kind !== 'sessions';
  const before = cursors[cursors.length - 1];
  const result = useQuery({
    queryKey: [POS, kind, search, before, registerId],
    queryFn: ({ signal }) =>
      request<ListResult>(
        `/pos/${kind}` + qs({ q: canSearch ? search : undefined, before, registerId }),
        undefined,
        undefined,
        { signal },
      ),
  });
  return (
    <section className="pos-pane-body">
      <div className="pos-toolbar">
        {canSearch && (
          <label className="pos-search-field">
            <Search size={16} aria-hidden="true" />
            <span className="sr-only">Search by receipt number</span>
            <input
              className="pos-input"
              type="search"
              placeholder="Search by receipt number"
              value={filter}
              onChange={(event) => {
                setFilter(event.target.value);
                setCursors(['']);
              }}
            />
          </label>
        )}
        <span className="pos-spacer" />
        {kind === 'sales' && (
          <a className="button secondary" href={'/api/pos/export/sales' + qs({ q: search })}>
            Export receipts
          </a>
        )}
      </div>
      {result.isPending && <p role="status">Loading records…</p>}
      {result.isError && <p role="alert">{result.error.message}</p>}
      {result.data && <PosTable rows={result.data.items} columns={columns[kind]} onOpen={setSelected} />}
      {(cursors.length > 1 || result.data?.next) && (
        <div className="pos-toolbar">
          <button
            className="button secondary"
            disabled={cursors.length === 1 || result.isPending}
            onClick={() => setCursors(cursors.slice(0, -1))}
          >
            Previous page
          </button>
          <button
            className="button secondary"
            disabled={!result.data?.next}
            onClick={() => setCursors([...cursors, result.data!.next])}
          >
            Next page
          </button>
        </div>
      )}
      {selected && <HistoryDetail key={selected} kind={kind} id={selected} onClose={() => setSelected('')} />}
    </section>
  );
}

/** Receipts tab: sale receipts and return receipts (a CASHIER: their own). */
export function PosReceipts() {
  const [kind, setKind] = useState<'sales' | 'returns'>('sales');
  return (
    <>
      <div className="pos-pane-body">
        <div className="pos-segment" role="group" aria-label="Receipt type">
          <button type="button" aria-pressed={kind === 'sales'} onClick={() => setKind('sales')}>
            Sales
          </button>
          <button type="button" aria-pressed={kind === 'returns'} onClick={() => setKind('returns')}>
            Returns and voids
          </button>
        </div>
      </div>
      <PosHistory key={kind} kind={kind} />
    </>
  );
}

function HistoryDetail({ kind, id, onClose }: { kind: History; id: string; onClose: () => void }) {
  const { can } = useWorkspace();
  const [, updateParams] = useUrlParams();
  const refresh = usePosRefresh();
  const path = `/pos/${kind}/${encodeURIComponent(id)}`;
  const [action, setAction] = useState<'reprint' | 'review' | null>(null);
  const detail = useQuery({
    queryKey: [POS, kind, id],
    queryFn: ({ signal }) =>
      request<SessionReport | Receipt | ReturnReceipt>(path, undefined, undefined, { signal }),
  });
  if (action)
    return (
      <ReasonDialog
        title={action === 'review' ? 'Approve session count' : 'Reprint receipt'}
        submit={action === 'review' ? 'Approve count' : 'Print copy'}
        optional={action === 'reprint'}
        onClose={() => setAction(null)}
        run={async (reason, key) => {
          if (action === 'review') await request(path + '/review', { note: reason }, key);
          else printHtml(receiptHtml(await request<Receipt>(path + '/reprint', { reason }, key)));
          void refresh();
        }}
      />
    );
  const data = detail.data;
  const sale = data && 'sale' in data ? data : undefined;
  const returned = data && 'return' in data ? data : undefined;
  const report = data && 'session' in data ? data : undefined;
  const number = text(sale?.sale.number ?? returned?.return.number ?? report?.session.number);
  return (
    <Overlay wide title={number || 'POS record'} onClose={onClose}>
      <div className="pos-pane-body">
        {detail.isPending && <p role="status">Loading record…</p>}
        {detail.isError && <p role="alert">{detail.error.message}</p>}
        {report && <SessionReportView report={report} />}
        {sale && <SaleDetail receipt={sale} />}
        {returned && <ReturnDetail receipt={returned} />}
      </div>
      <div className="dialog-footer">
        <button className="button secondary" onClick={onClose}>
          Done
        </button>
        {sale && can('SALES', 'CASHIER') && (
          <button className="button primary" onClick={() => setAction('reprint')}>
            Reprint
          </button>
        )}
        {sale?.sale.status === 'COMPLETED' && can('SALES', 'CASHIER') && (
          <button
            className="button secondary"
            onClick={() => {
              onClose();
              updateParams({ tab: null, panel: 'return', receipt: text(sale.sale.number) });
            }}
          >
            Request correction
          </button>
        )}
        {returned && (
          <button className="button secondary" onClick={() => printHtml(returnReceiptHtml(returned, true))}>
            Print return copy
          </button>
        )}
        {report?.session.status === 'REVIEW' && can(...MANAGERS) && (
          <button className="button primary" onClick={() => setAction('review')}>
            Review count
          </button>
        )}
      </div>
    </Overlay>
  );
}

function Facts({ rows }: { rows: [string, ReactNode][] }) {
  return (
    <dl className="pos-facts">
      {rows.map(([label, value]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}

function SaleDetail({ receipt }: { receipt: Receipt }) {
  const s = receipt.sale;
  return (
    <>
      <Facts
        rows={[
          ['Status', <StatusBadge key="status" kind="sale" value={s.status} />],
          ['Business date', text(s.business_date)],
          ['Register', text(s.register_name)],
          ['Session', text(s.session_number)],
          ['Cashier', text(s.cashier)],
          ['Customer', text(s.customer_name)],
          ...(s.invoice_number ? [['Invoice', text(s.invoice_number)] as [string, ReactNode]] : []),
          ...(s.status === 'VOIDED' ? [['Voided by', text(s.voided_by_name)] as [string, ReactNode]] : []),
        ]}
      />
      <PosTable
        rows={receipt.lines}
        columns={[
          ['Item', 'description'],
          ['Quantity', 'quantity', (row) => `${text(row.quantity)} ${text(row.unit)}`],
          ['Returned', 'returned_quantity'],
          ['Tax code', 'tax_code'],
          moneyColumn('Total', 'gross_amount'),
          ...('cost_amount' in (receipt.lines[0] ?? {}) ? [moneyColumn('Cost', 'cost_amount')] : []),
        ]}
      />
      <h4>Payments</h4>
      <PosTable
        rows={receipt.tenders}
        columns={[
          ['Method', 'name'],
          moneyColumn('Amount', 'amount'),
          moneyColumn('Tendered', 'tendered'),
          ['Reference', 'reference'],
          moneyColumn('Refunded', 'refunded_amount'),
        ]}
      />
      <div className="pos-totals">
        <span>Tax</span>
        <b>
          <Money value={s.tax_amount} />
        </b>
        <span>Change given</span>
        <b>
          <Money value={s.change_amount} dash={false} />
        </b>
        <span className="pos-grand">Total</span>
        <b className="pos-grand">
          <Money value={s.total_amount} />
        </b>
      </div>
      {receipt.returns.length > 0 && (
        <>
          <h4>Returns against this receipt</h4>
          <PosTable
            rows={receipt.returns}
            columns={[
              ['Return', 'number'],
              ['Kind', 'kind', (row) => (row.kind === 'POST_VOID' ? 'Void' : 'Return')],
              moneyColumn('Total', 'total_amount'),
            ]}
          />
        </>
      )}
    </>
  );
}

function ReturnDetail({ receipt }: { receipt: ReturnReceipt }) {
  const r = receipt.return;
  return (
    <>
      <Facts
        rows={[
          ['Kind', r.kind === 'POST_VOID' ? 'Void of a receipt' : 'Return'],
          ['Business date', text(r.business_date)],
          ['Register', text(r.register_name)],
          ['Original receipt', text(r.sale_number) || 'No receipt'],
          ['Customer', text(r.customer_name) || 'Walk-in customer'],
          ['Recorded by', text(r.created_by_name)],
          ['Reason', text(r.reason)],
        ]}
      />
      <PosTable
        rows={receipt.lines}
        columns={[
          ['Item', 'description'],
          ['Quantity', 'quantity', (row) => `${text(row.quantity)} ${text(row.unit)}`],
          ['Stock', 'restock', (row) => RESTOCK[text(row.restock)] ?? text(row.restock)],
          moneyColumn('Total', 'gross_amount'),
        ]}
      />
      <h4>Refunds</h4>
      <PosTable
        rows={receipt.refunds}
        columns={[
          ['Method', 'name'],
          moneyColumn('Amount', 'amount'),
          ['Reference', 'reference'],
          ['Customer receipt', 'receipt_number'],
        ]}
      />
      <div className="pos-totals">
        <span className="pos-grand">Total refunded</span>
        <b className="pos-grand">
          <Money value={r.total_amount} />
        </b>
      </div>
    </>
  );
}

const RESTOCK: Record<string, string> = {
  ORIGINAL_LOT: 'Back to the original lot',
  QUARANTINE: 'Quarantine',
  NONE: 'Not stocked',
};

/** The X report of an open session or the Z report of a counted one (blind for the cashier while open). */
export function SessionReportView({ report }: { report: SessionReport }) {
  const s = report.session;
  return (
    <>
      <h3>
        {report.kind === 'X' ? 'X report (session still open)' : 'Z report'} · {text(s.business_date)}
      </h3>
      <Facts
        rows={[
          ['Status', <StatusBadge key="status" kind="session" value={s.status} />],
          ['Cashier', text(s.cashier)],
          ['Opening cash', <Money key="float" value={s.opening_float} />],
          [
            'Expected cash',
            report.blind ? (
              'Shown after the blind count'
            ) : (
              <Money key="expected" value={report.expected_cash ?? s.expected_cash} />
            ),
          ],
          ...(report.kind === 'Z'
            ? ([
                ['Counted cash', <Money key="counted" value={s.counted_cash} />],
                ['Over / short', <Variance key="variance" value={s.variance} />],
              ] as [string, ReactNode][])
            : []),
          ...(s.review_note ? [['Review note', text(s.review_note)] as [string, ReactNode]] : []),
        ]}
      />
      <h4>Activity</h4>
      <Facts
        rows={[
          ['Receipts', text(report.sales.completed)],
          ['Sales', <Money key="sales" value={report.sales.total_amount} />],
          ['Discounts', <Money key="disc" value={report.sales.discount_total} dash={false} />],
          ['Tax', <Money key="tax" value={report.sales.tax_amount} dash={false} />],
          ['Returns', `${text(report.returns.returns)} · ${moneyText(report.returns.returned_amount)}`],
          ['Voided receipts', `${text(report.sales.voided)} · ${moneyText(report.sales.voided_amount)}`],
          ['Line and cart voids', `${text(report.voids?.events)} · ${moneyText(report.voids?.amount)}`],
          ['Cash in', <Money key="in" value={report.cash.cash_in} dash={false} />],
          ['Cash out', <Money key="out" value={report.cash.cash_out} dash={false} />],
          ['Drawer opened without a sale', text(report.cash.no_sales)],
          ['Parked sales', text(report.parked)],
          ...('cost_amount' in report.sales
            ? ([['Cost of sales', <Money key="cost" value={report.sales.cost_amount} />]] as [
                string,
                ReactNode,
              ][])
            : []),
        ]}
      />
      {report.methods && report.methods.length > 0 && (
        <>
          <h4>Payment methods</h4>
          <PosTable
            rows={report.methods}
            columns={[
              ['Method', 'name'],
              moneyColumn('Taken', 'taken'),
              moneyColumn('Refunded', 'refunded'),
              moneyColumn('Net', 'net'),
              moneyColumn('Expected', 'expected'),
              moneyColumn('Counted', 'counted'),
              ['Over / short', 'variance', (row) => <Variance value={row.variance} />],
            ]}
          />
        </>
      )}
      {report.tax && report.tax.length > 0 && (
        <>
          <h4>Tax</h4>
          <PosTable
            rows={report.tax}
            columns={[
              ['Tax code', 'code'],
              moneyColumn('Net', 'net_amount'),
              moneyColumn('Tax', 'tax_amount'),
            ]}
          />
        </>
      )}
      {report.overrides && report.overrides.length > 0 && (
        <>
          <h4>Manager approvals</h4>
          <PosTable
            rows={report.overrides}
            columns={[
              ['Approval', 'action', (row) => OVERRIDE_LABELS[text(row.action)] ?? text(row.action)],
              ['Used', 'used'],
            ]}
          />
        </>
      )}
    </>
  );
}

const moneyText = (value: unknown) => (value === null || value === undefined ? '—' : posMoney(value));

export function PosReports() {
  const [range, setRange] = useState({ from: '', to: '' });
  const result = useQuery({
    queryKey: [POS, 'reports', range],
    queryFn: ({ signal }) =>
      request<PosReport>('/pos/reports/summary' + qs(range), undefined, undefined, { signal }),
  });
  const cost = !!result.data?.days.some((row) => 'margin_amount' in row);
  return (
    <section className="pos-pane-body">
      <div className="pos-toolbar">
        <label>
          From{' '}
          <input
            type="date"
            value={range.from}
            onChange={(event) => setRange({ ...range, from: event.target.value })}
          />
        </label>
        <label>
          To{' '}
          <input
            type="date"
            value={range.to}
            onChange={(event) => setRange({ ...range, to: event.target.value })}
          />
        </label>
        {result.data && (
          <a className="button secondary" href={'/api/pos/export/report' + qs(range)}>
            Export daily report
          </a>
        )}
      </div>
      {result.isPending && <p role="status">Loading sales report…</p>}
      {result.isError && <p role="alert">{result.error.message}</p>}
      {result.data && (
        <>
          <p className="pos-muted">
            {result.data.from} to {result.data.to} (the last seven days unless you choose dates).
          </p>
          <h3>Sales by day and register</h3>
          <PosTable
            rows={result.data.days}
            columns={[
              ['Business date', 'business_date'],
              ['Register', 'register_code'],
              ['Receipts', 'receipts'],
              moneyColumn('Sales', 'sales_amount'),
              moneyColumn('Discounts', 'discount_total'),
              moneyColumn('Tax', 'tax_amount'),
              moneyColumn('Returns', 'returns_amount'),
              moneyColumn('Net sales', 'net_sales'),
              ...(cost ? [moneyColumn('Cost', 'cost_amount'), moneyColumn('Margin', 'margin_amount')] : []),
            ]}
          />
          <h3>Payments</h3>
          <PosTable
            rows={result.data.methods}
            columns={[
              ['Method', 'name'],
              moneyColumn('Taken', 'taken'),
              moneyColumn('Refunded', 'refunded'),
              moneyColumn('Net', 'net'),
            ]}
          />
          <h3>Cashiers</h3>
          <PosTable
            rows={result.data.cashiers}
            columns={[
              ['Cashier', 'cashier'],
              ['Receipts', 'receipts'],
              ['Voided receipts', 'voided'],
              moneyColumn('Sales', 'total_amount'),
            ]}
          />
          <h3>Sessions and over / short</h3>
          <PosTable
            rows={result.data.sessions}
            columns={[
              ['Session', 'number'],
              ['Business date', 'business_date'],
              ['Register', 'register_code'],
              ['Cashier', 'cashier'],
              ['Status', 'status', (row) => <StatusBadge value={row.status} kind="session" />],
              moneyColumn('Expected cash', 'expected_cash'),
              moneyColumn('Counted cash', 'counted_cash'),
              ['Over / short', 'variance', (row) => <Variance value={row.variance} />],
            ]}
          />
          <h3>Manager approvals and voids</h3>
          <PosTable
            rows={result.data.overrides}
            columns={[
              ['Approval', 'action', (row) => OVERRIDE_LABELS[text(row.action)] ?? text(row.action)],
              ['Used', 'used'],
              moneyColumn('Amount', 'amount'),
            ]}
          />
          <p>
            Line and cart voids: {text(result.data.voids.events)} · {moneyText(result.data.voids.amount)}
          </p>
        </>
      )}
    </section>
  );
}

type PosReport = {
  from: string;
  to: string;
  days: Rec[];
  methods: Rec[];
  cashiers: Rec[];
  sessions: Rec[];
  overrides: Rec[];
  voids: Rec;
};
