import { useDeferredValue, useState } from 'react';
import type { ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { printHtml } from '../receivables/statement';
import { MANAGERS, POS, qs, usePosRefresh } from './api';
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

export function PosHistory({ kind }: { kind: History }) {
  const [filter, setFilter] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState('');
  const search = useDeferredValue(filter.trim());
  const canSearch = kind !== 'sessions';
  const before = cursors[cursors.length - 1];
  const result = useQuery({
    queryKey: [POS, kind, search, before],
    queryFn: ({ signal }) =>
      request<ListResult>(
        `/pos/${kind}` + qs({ q: canSearch ? search : undefined, before }),
        undefined,
        undefined,
        { signal },
      ),
  });
  return (
    <section className="pos-pane-body">
      <div className="pos-toolbar">
        {canSearch && (
          <label>
            Search by receipt number{' '}
            <input
              className="pos-input"
              value={filter}
              onChange={(event) => {
                setFilter(event.target.value);
                setCursors(['']);
              }}
            />
          </label>
        )}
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

function HistoryDetail({ kind, id, onClose }: { kind: History; id: string; onClose: () => void }) {
  const { can } = useWorkspace();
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
        {report && (
          <>
            <h3>{report.kind} report</h3>
            <dl className="pos-totals">
              <dt>Status</dt>
              <dd>
                <StatusBadge kind="session" value={report.session.status} />
              </dd>
              <dt>Opening cash</dt>
              <dd>
                <Money value={report.session.opening_float} />
              </dd>
              <dt>Expected cash</dt>
              <dd>
                {report.blind ? (
                  'Available after close'
                ) : (
                  <Money value={report.expected_cash ?? report.session.expected_cash} />
                )}
              </dd>
              {!report.blind && (
                <>
                  <dt>Counted cash</dt>
                  <dd>
                    <Money value={report.session.counted_cash} />
                  </dd>
                  <dt>Over / short</dt>
                  <dd>
                    <Variance value={report.session.variance} />
                  </dd>
                </>
              )}
            </dl>
            {report.methods && (
              <PosTable
                rows={report.methods}
                columns={[['Payment method', 'name'], moneyColumn('Expected', 'expected')]}
              />
            )}
          </>
        )}
        {(sale || returned) && (
          <>
            <PosTable
              rows={(sale ?? returned)!.lines}
              columns={[
                ['Item', 'description'],
                ['Quantity', 'quantity'],
                moneyColumn('Total', 'gross_amount'),
              ]}
            />
            <div className="pos-totals">
              <span>Total</span>
              <b>
                <Money value={sale?.sale.total_amount ?? returned?.return.total_amount} />
              </b>
            </div>
          </>
        )}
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

export function PosReports() {
  const [range, setRange] = useState({ from: '', to: '' });
  const result = useQuery({
    queryKey: [POS, 'reports', range],
    queryFn: ({ signal }) =>
      request<{ days: Rec[]; methods: Rec[]; cashiers: Rec[] }>(
        '/pos/reports/summary' + qs(range),
        undefined,
        undefined,
        { signal },
      ),
  });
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
          <h3>Sales by day and register</h3>
          <PosTable
            rows={result.data.days}
            columns={[
              ['Business date', 'business_date'],
              ['Register', 'register_code'],
              ['Receipts', 'receipts'],
              moneyColumn('Sales', 'sales_amount'),
              moneyColumn('Returns', 'returns_amount'),
              moneyColumn('Net sales', 'net_sales'),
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
              ['Voids', 'voided'],
              moneyColumn('Sales', 'total_amount'),
            ]}
          />
        </>
      )}
    </section>
  );
}
