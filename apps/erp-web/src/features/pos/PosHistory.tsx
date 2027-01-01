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
import { Tabs } from '../../motion/motion';
import { posMoney } from './money';
import { printReceipt } from './printer/printing';
import { SnapshotNote } from '../documents/SnapshotNote';
import { withSnapshotLines, withSnapshotRegister } from '../documents/snapshot';
import { MANAGERS, OVERRIDE_LABELS, POS, qs, SESSION_POLL_MS, usePosRefresh, useRegisters } from './api';
import type { Rec, Receipt, ReturnReceipt, SessionCounts, SessionReport } from './api';
import { OfflineSyncReview } from './OfflineSyncReview';
import { receiptHtml, returnReceiptHtml } from './receipt';
import { CloseSession } from './TillActions';
import { SESSION_FILTERS, sessionFilter } from './shellNav';
import { reportActions } from './shiftRecovery';
import type { SessionFilter } from './shellNav';
import { Money, opt, PosDialog, ReasonDialog, StatusBadge, str, Variance } from './shared';
import { TransferBadge } from './BankTransferTender';
import { SendReceipt } from './SendReceipt';
import { useLocale } from '../i18n/LocaleProvider';
import type { Translate } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

type History = 'sessions' | 'sales' | 'returns';
type ListResult = { items: Row[]; next: string; counts?: SessionCounts };
/** The label is an English key of the shop catalogs; `render` gets the translator for module-level columns. */
type Column = [label: ShopText, key: string, render?: (row: Rec, t: Translate) => ReactNode];
type Fact = [label: ShopText, value: ReactNode];
const moneyColumn = (label: ShopText, key: string): Column => [
  label,
  key,
  (row) => <Money value={row[key]} />,
];
const FILTER_LABELS: Record<SessionFilter, ShopText> = {
  open: 'Open',
  review: 'Needs review',
  stale: 'Open from an earlier day',
  closed: 'Closed',
  all: 'All shifts',
};
const sessionColumns: Column[] = [
  ['Session', 'number'],
  ['Business date', 'business_date'],
  ['Register', 'register_code'],
  ['Cashier', 'cashier'],
  ['Status', 'status', (row) => <StatusBadge value={row.status} kind="session" />],
];
const varianceColumn: Column = ['Over / short', 'variance', (row) => <Variance value={row.variance} />];
/** V123: sales taken offline in the shift, and those still waiting on a till (as its device last reported). */
const offlineColumn: Column = [
  'Offline',
  'offline_sales',
  (row, t) => {
    const parts = [];
    if (Number(row.offline_sales ?? 0) > 0)
      parts.push(t('{count} synced', { count: text(row.offline_sales) }));
    if (Number(row.waiting_sync ?? 0) > 0)
      parts.push(t('{count} waiting', { count: text(row.waiting_sync) }));
    if (Number(row.offline_review ?? 0) > 0)
      parts.push(t('{count} to review', { count: text(row.offline_review) }));
    return parts.join(' · ') || '–';
  },
];

export function PosTable({
  rows,
  columns,
  onOpen,
}: {
  rows: Rec[];
  columns: Column[];
  onOpen?: (id: string) => void;
}) {
  const { t } = useLocale();
  if (!rows.length) return <p className="pos-muted">{t('No records found.')}</p>;
  return (
    <div className="table-wrap">
      <table className="table">
        <thead>
          <tr>
            {columns.map(([label, key]) => (
              <th key={key} scope="col">
                {t(label)}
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
                    (render?.(row, t) ?? text(row[key]))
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
  sessions: [...sessionColumns, offlineColumn, varianceColumn],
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

/** The back-office session queue. Keep filters in the URL for direct links from Attention. */
export function PosSessions() {
  const [params] = useUrlParams();
  const filter = sessionFilter(params.get('shiftFilter'));
  const registerId = params.get('shiftRegister') || undefined;
  return (
    <>
      <OfflineSyncReview />
      <PosHistory
        kind="sessions"
        sessionStatus={filter}
        registerId={registerId}
        openId={params.get('shift') || undefined}
      />
    </>
  );
}

export function PosHistory({
  kind,
  registerId,
  sessionStatus,
  openId,
}: {
  kind: History;
  registerId?: string;
  sessionStatus?: SessionFilter;
  /** A record to open first (`?shift=` from the till's Recover shift link). */
  openId?: string;
}) {
  const { t } = useLocale();
  const [, updateUrl] = useUrlParams();
  const [filter, setFilter] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState(openId ?? '');
  const scope = `${sessionStatus ?? ''}:${registerId ?? ''}`;
  const [previousScope, setPreviousScope] = useState(scope);
  if (scope !== previousScope) {
    setPreviousScope(scope);
    setCursors(['']);
    setSelected('');
  }
  const search = useDeferredValue(filter.trim());
  const canSearch = kind !== 'sessions';
  const before = cursors[cursors.length - 1];
  const result = useQuery({
    queryKey: [POS, kind, search, before, registerId, sessionStatus],
    queryFn: ({ signal }) =>
      request<ListResult>(
        `/pos/${kind}` +
          qs({ q: canSearch ? search : undefined, before, registerId, status: sessionStatus?.toUpperCase() }),
        undefined,
        undefined,
        { signal },
      ),
    refetchInterval: sessionStatus ? SESSION_POLL_MS : false,
  });
  const tableColumns: Column[] = sessionStatus
    ? [
        ...sessionColumns,
        ['Receipts', 'sales'],
        moneyColumn('Sales total', 'total_amount'),
        ...(sessionStatus === 'open' || sessionStatus === 'stale'
          ? []
          : [
              moneyColumn('Expected cash', 'expected_cash'),
              moneyColumn('Counted cash', 'counted_cash'),
              varianceColumn,
            ]),
      ]
    : columns[kind];
  return (
    <section className="pos-pane-body">
      {sessionStatus && (
        <SessionFilters
          filter={sessionStatus}
          registerId={registerId}
          counts={result.data?.counts}
          fetching={result.isFetching}
          refresh={() => void result.refetch()}
        />
      )}
      {canSearch && (
        <div className="pos-toolbar">
          <label className="search-input pos-receipt-search">
            <Search size={16} aria-hidden="true" />
            <span className="sr-only">{t('Search by receipt number')}</span>
            <input
              type="search"
              placeholder={t('Search by receipt number')}
              value={filter}
              onChange={(event) => {
                setFilter(event.target.value);
                setCursors(['']);
              }}
            />
          </label>
          <span className="pos-spacer" />
          {kind === 'sales' && (
            <a className="button secondary" href={'/api/pos/export/sales' + qs({ q: search })}>
              {t('Export receipts')}
            </a>
          )}
        </div>
      )}
      {result.isPending && <p role="status">{t('Loading records…')}</p>}
      {result.isError && <p role="alert">{result.error.message}</p>}
      {result.data && <PosTable rows={result.data.items} columns={tableColumns} onOpen={setSelected} />}
      {(cursors.length > 1 || result.data?.next) && (
        <div className="pos-toolbar">
          <button
            className="button secondary"
            disabled={cursors.length === 1 || result.isPending}
            onClick={() => setCursors(cursors.slice(0, -1))}
          >
            {t('Previous page')}
          </button>
          <button
            className="button secondary"
            disabled={!result.data?.next}
            onClick={() => setCursors([...cursors, result.data!.next])}
          >
            {t('Next page')}
          </button>
        </div>
      )}
      {selected && (
        <HistoryDetail
          key={selected}
          kind={kind}
          id={selected}
          live={!!sessionStatus}
          onClose={() => {
            setSelected('');
            if (openId) updateUrl({ shift: null });
          }}
        />
      )}
    </section>
  );
}

function SessionFilters({
  filter,
  registerId,
  counts,
  fetching,
  refresh,
}: {
  filter: SessionFilter;
  registerId?: string;
  counts?: ListResult['counts'];
  fetching: boolean;
  refresh: () => void;
}) {
  const { t } = useLocale();
  const [, update] = useUrlParams();
  const registers = useRegisters();
  const options = registers.data?.items ?? [];
  return (
    <>
      <Tabs
        compact
        label={t('Shift status')}
        items={SESSION_FILTERS.map((key) => ({
          value: key,
          label: t(FILTER_LABELS[key]),
          count: key === 'all' || !counts ? undefined : counts[key],
        }))}
        value={filter}
        onChange={(key) => update({ shiftFilter: key })}
      />
      <div className="pos-toolbar">
        <label className="pos-register-filter">
          {t('Register')}
          <select
            value={registerId ?? ''}
            onChange={(event) => update({ shiftRegister: event.target.value })}
          >
            <option value="">{t('All registers')}</option>
            {registerId && !options.some((option) => option.id === registerId) && (
              <option value={registerId}>
                {registers.isPending ? t('Loading register…') : t('Unavailable register')}
              </option>
            )}
            {options.map((option) => (
              <option key={text(option.id)} value={text(option.id)}>
                {text(option.name)}
              </option>
            ))}
          </select>
        </label>
        <span className="pos-spacer" />
        {registers.isError && <span role="alert">{t('Register filters could not be loaded.')}</span>}
        <button type="button" className="button secondary small" disabled={fetching} onClick={refresh}>
          {t('Refresh shifts')}
        </button>
      </div>
    </>
  );
}

/** Receipts tab: sale receipts and return receipts (a CASHIER: their own). */
export function PosReceipts() {
  const { t } = useLocale();
  const [kind, setKind] = useState<'sales' | 'returns'>('sales');
  return (
    <>
      <Tabs
        compact
        label={t('Receipt type')}
        items={[
          { value: 'sales', label: t('Sales') },
          { value: 'returns', label: t('Returns and voids') },
        ]}
        value={kind}
        onChange={(value) => setKind(value === 'returns' ? 'returns' : 'sales')}
      />
      <PosHistory key={kind} kind={kind} />
    </>
  );
}

function HistoryDetail({
  kind,
  id,
  live,
  onClose,
}: {
  kind: History;
  id: string;
  live: boolean;
  onClose: () => void;
}) {
  const { t } = useLocale();
  const { can } = useWorkspace();
  const [, updateParams] = useUrlParams();
  const refresh = usePosRefresh();
  const path = `/pos/${kind}/${encodeURIComponent(id)}`;
  const [action, setAction] = useState<'reprint' | 'review' | 'recover' | null>(null);
  const detail = useQuery({
    queryKey: [POS, kind, id],
    queryFn: ({ signal }) =>
      request<SessionReport | Receipt | ReturnReceipt>(path, undefined, undefined, { signal }),
    refetchInterval: ({ state: { data } }) =>
      live && data && 'session' in data && data.session.status !== 'CLOSED' ? SESSION_POLL_MS : false,
  });
  const data = detail.data;
  const sale = data && 'sale' in data ? data : undefined;
  const returned = data && 'return' in data ? data : undefined;
  const report = data && 'session' in data ? data : undefined;
  const gate = report ? reportActions(report, can(...MANAGERS), t) : null;
  if (action === 'recover' && report)
    return (
      <CloseSession
        recovery
        sessionId={id}
        methods={report.recovery_methods ?? []}
        onClose={() => setAction(null)}
        onDone={() => void refresh()}
      />
    );
  if (action === 'review')
    return (
      <PosDialog
        title={t('Review cash count')}
        subtitle={t(
          'Approving this count closes the shift. Enter a new amount only if you recounted the drawer.',
        )}
        submit={t('Approve and close shift')}
        onClose={() => setAction(null)}
        run={async (form, key) => {
          await request(path + '/review', { note: str(form, 'note'), recountedCash: opt(form, 'cash') }, key);
          await refresh();
        }}
      >
        <Facts
          rows={[
            ['Expected cash', <Money key="expected" value={report?.session.expected_cash} />],
            ['Submitted count', <Money key="counted" value={report?.session.counted_cash} />],
          ]}
        />
        <label>
          {t('Recounted cash (optional)')}
          <input name="cash" type="number" min="0" max="999999999999.99" step="0.01" />
        </label>
        <label>
          {t('Review note')}
          <textarea name="note" required minLength={3} maxLength={400} rows={3} />
        </label>
      </PosDialog>
    );
  if (action === 'reprint')
    return (
      <ReasonDialog
        title={t('Reprint receipt')}
        submit={t('Print copy')}
        optional
        onClose={() => setAction(null)}
        run={async (reason, key) => {
          await printReceipt(receiptHtml(await request<Receipt>(path + '/reprint', { reason }, key)));
          void refresh();
        }}
      />
    );
  const number = text(sale?.sale.number ?? returned?.return.number ?? report?.session.number);
  return (
    <Overlay wide title={number || t('POS record')} onClose={onClose}>
      <div className="pos-pane-body">
        {detail.isPending && <p role="status">{t('Loading record…')}</p>}
        {detail.isError && <p role="alert">{detail.error.message}</p>}
        {report && <SessionReportView report={report} />}
        {gate?.notice && <p className="pos-muted">{gate.notice}</p>}
        {sale && <SaleDetail receipt={sale} />}
        {sale?.sale.status === 'COMPLETED' && can('SALES', 'CASHIER') && <SendReceipt saleId={id} />}
        {returned && <ReturnDetail receipt={returned} />}
      </div>
      <div className="dialog-footer">
        <button className="button secondary" onClick={onClose}>
          {t('Done')}
        </button>
        {sale && can('SALES', 'CASHIER') && (
          <button className="button primary" onClick={() => setAction('reprint')}>
            {t('Reprint')}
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
            {t('Request correction')}
          </button>
        )}
        {returned && (
          <button
            className="button secondary"
            onClick={() => printReceipt(returnReceiptHtml(returned, true))}
          >
            {t('Print return copy')}
          </button>
        )}
        {gate?.recover && (
          <button className="button primary" onClick={() => setAction('recover')}>
            {t('Recover shift')}
          </button>
        )}
        {gate?.review && (
          <button className="button primary" onClick={() => setAction('review')}>
            {t('Review count')}
          </button>
        )}
      </div>
    </Overlay>
  );
}

function Facts({ rows }: { rows: Fact[] }) {
  const { t } = useLocale();
  return (
    <dl className="pos-facts">
      {rows.map(([label, value]) => (
        <div key={label}>
          <dt>{t(label)}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}

function SaleDetail({ receipt }: { receipt: Receipt }) {
  const { t } = useLocale();
  const s = withSnapshotRegister(receipt.sale, receipt.snapshot);
  return (
    <>
      <SnapshotNote snapshot={receipt.snapshot} party="Customer" />
      <Facts
        rows={[
          ['Status', <StatusBadge key="status" kind="sale" value={s.status} />],
          ['Business date', text(s.business_date)],
          ['Register', text(s.register_name)],
          ['Session', text(s.session_number)],
          ['Cashier', text(s.cashier)],
          ['Customer', text(s.customer_name)],
          ...(s.invoice_number ? [['Invoice', text(s.invoice_number)] as Fact] : []),
          ...(s.status === 'VOIDED' ? [['Voided by', text(s.voided_by_name)] as Fact] : []),
        ]}
      />
      <PosTable
        rows={withSnapshotLines(receipt.lines, receipt.snapshot, receipt.sale.id)}
        columns={[
          ['Item', 'description'],
          ['Quantity', 'quantity', (row) => `${text(row.quantity)} ${text(row.unit)}`],
          ['Returned', 'returned_quantity'],
          ['Tax code', 'tax_code'],
          moneyColumn('Total', 'gross_amount'),
          ...('cost_amount' in (receipt.lines[0] ?? {}) ? [moneyColumn('Cost', 'cost_amount')] : []),
        ]}
      />
      <h4>{t('Payments')}</h4>
      <PosTable
        rows={receipt.tenders}
        columns={[
          ['Method', 'name'],
          moneyColumn('Amount', 'amount'),
          moneyColumn('Tendered', 'tendered'),
          ['Reference', 'reference'],
          ...(receipt.tenders.some((tender) => tender.verification_status)
            ? [
                [
                  'Verification',
                  'verification_status',
                  (row: Rec) => <TransferBadge value={row.verification_status} />,
                ] as Column,
              ]
            : []),
          moneyColumn('Refunded', 'refunded_amount'),
        ]}
      />
      <div className="pos-totals">
        <span>{t('Tax')}</span>
        <b>
          <Money value={s.tax_amount} />
        </b>
        <span>{t('Change given')}</span>
        <b>
          <Money value={s.change_amount} dash={false} />
        </b>
        <span className="pos-grand">{t('Total')}</span>
        <b className="pos-grand">
          <Money value={s.total_amount} />
        </b>
      </div>
      {receipt.returns.length > 0 && (
        <>
          <h4>{t('Returns against this receipt')}</h4>
          <PosTable
            rows={receipt.returns}
            columns={[
              ['Return', 'number'],
              ['Kind', 'kind', (row) => (row.kind === 'POST_VOID' ? t('Void') : t('Return'))],
              moneyColumn('Total', 'total_amount'),
            ]}
          />
        </>
      )}
    </>
  );
}

function ReturnDetail({ receipt }: { receipt: ReturnReceipt }) {
  const { t } = useLocale();
  const r = withSnapshotRegister(receipt.return, receipt.snapshot);
  return (
    <>
      <SnapshotNote snapshot={receipt.snapshot} party="Customer" />
      <Facts
        rows={[
          ['Kind', r.kind === 'POST_VOID' ? t('Void of a receipt') : t('Return')],
          ['Business date', text(r.business_date)],
          ['Register', text(r.register_name)],
          ['Original receipt', text(r.sale_number) || t('No receipt')],
          ['Customer', text(r.customer_name) || t('Walk-in customer')],
          ['Recorded by', text(r.created_by_name)],
          ['Reason', text(r.reason)],
        ]}
      />
      <PosTable
        rows={receipt.lines}
        columns={[
          ['Item', 'description'],
          ['Quantity', 'quantity', (row) => `${text(row.quantity)} ${text(row.unit)}`],
          [
            'Stock',
            'restock',
            (row) => (RESTOCK[text(row.restock)] ? t(RESTOCK[text(row.restock)]) : text(row.restock)),
          ],
          moneyColumn('Total', 'gross_amount'),
        ]}
      />
      <h4>{t('Refunds')}</h4>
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
        <span className="pos-grand">{t('Total refunded')}</span>
        <b className="pos-grand">
          <Money value={r.total_amount} />
        </b>
      </div>
    </>
  );
}

const RESTOCK: Record<string, ShopText> = {
  ORIGINAL_LOT: 'Back to the original lot',
  QUARANTINE: 'Quarantine',
  NONE: 'Not stocked',
};

/** The X report of an open session or the Z report of a counted one (blind for the cashier while open). */
export function SessionReportView({ report }: { report: SessionReport }) {
  const { t } = useLocale();
  const s = report.session;
  return (
    <>
      <h3>
        {report.kind === 'X' ? t('X report (session still open)') : t('Z report')} · {text(s.business_date)}
      </h3>
      <Facts
        rows={[
          ['Status', <StatusBadge key="status" kind="session" value={s.status} />],
          ['Cashier', text(s.cashier)],
          ['Opening cash', <Money key="float" value={s.opening_float} />],
          [
            'Expected cash',
            report.blind ? (
              t('Shown after the blind count')
            ) : (
              <Money key="expected" value={report.expected_cash ?? s.expected_cash} />
            ),
          ],
          ...(report.kind === 'Z'
            ? ([
                ['Counted cash', <Money key="counted" value={s.counted_cash} />],
                ['Over / short', <Variance key="variance" value={s.variance} />],
              ] as Fact[])
            : []),
          ...(s.review_note ? [['Review note', text(s.review_note)] as Fact] : []),
          ...(s.recovery_reason ? [['Recovery reason', text(s.recovery_reason)] as Fact] : []),
          ...(s.close_note && !s.recovery_reason ? [['Count note', text(s.close_note)] as Fact] : []),
          ...(s.close_posting_date ? [['Closing accounting date', text(s.close_posting_date)] as Fact] : []),
          ...(s.handover_from_number
            ? [['Previous cashier shift', text(s.handover_from_number)] as Fact]
            : []),
          ...(s.counted_by_name ? [['Count submitted by', text(s.counted_by_name)] as Fact] : []),
          ...(s.reviewed_by_name ? [['Reviewed by', text(s.reviewed_by_name)] as Fact] : []),
        ]}
      />
      <h4>{t('Activity')}</h4>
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
          ...(report.offline
            ? ([
                [
                  'Offline sales',
                  `${text(report.offline.sales)} · ${moneyText(report.offline.amount)}` +
                    (Number(report.offline.settled_after_count ?? 0) > 0
                      ? ` (${t('{count} after the count', { count: text(report.offline.settled_after_count) })})`
                      : ''),
                ],
                [
                  'Offline, not yet posted',
                  t('{waiting} waiting on the till · {held} held · {review} to review', {
                    waiting: text(report.offline.waiting),
                    held: text(report.offline.held),
                    review: text(report.offline.to_review),
                  }),
                ],
              ] as Fact[])
            : []),
          ...('cost_amount' in report.sales
            ? ([['Cost of sales', <Money key="cost" value={report.sales.cost_amount} />]] as Fact[])
            : []),
        ]}
      />
      {report.methods && report.methods.length > 0 && (
        <>
          <h4>{t('Payment methods')}</h4>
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
          <h4>{t('Tax')}</h4>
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
          <h4>{t('Manager approvals')}</h4>
          <PosTable
            rows={report.overrides}
            columns={[
              [
                'Approval',
                'action',
                (row, tr) =>
                  OVERRIDE_LABELS[text(row.action)]
                    ? tr(OVERRIDE_LABELS[text(row.action)])
                    : text(row.action),
              ],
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
  const { t } = useLocale();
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
          {t('From')}{' '}
          <input
            type="date"
            value={range.from}
            onChange={(event) => setRange({ ...range, from: event.target.value })}
          />
        </label>
        <label>
          {t('To')}{' '}
          <input
            type="date"
            value={range.to}
            onChange={(event) => setRange({ ...range, to: event.target.value })}
          />
        </label>
        {result.data && (
          <a className="button secondary" href={'/api/pos/export/report' + qs(range)}>
            {t('Export daily report')}
          </a>
        )}
      </div>
      {result.isPending && <p role="status">{t('Loading sales report…')}</p>}
      {result.isError && <p role="alert">{result.error.message}</p>}
      {result.data && (
        <>
          <p className="pos-muted">
            {t('{from} to {to} (the last seven days unless you choose dates).', {
              from: result.data.from,
              to: result.data.to,
            })}
          </p>
          <h3>{t('Sales by day and register')}</h3>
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
          <h3>{t('Payments')}</h3>
          <PosTable
            rows={result.data.methods}
            columns={[
              ['Method', 'name'],
              moneyColumn('Taken', 'taken'),
              moneyColumn('Refunded', 'refunded'),
              moneyColumn('Net', 'net'),
            ]}
          />
          <h3>{t('Cashiers')}</h3>
          <PosTable
            rows={result.data.cashiers}
            columns={[
              ['Cashier', 'cashier'],
              ['Receipts', 'receipts'],
              ['Voided receipts', 'voided'],
              moneyColumn('Sales', 'total_amount'),
            ]}
          />
          <h3>{t('Sessions and over / short')}</h3>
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
          <h3>{t('Manager approvals and voids')}</h3>
          <PosTable
            rows={result.data.overrides}
            columns={[
              [
                'Approval',
                'action',
                (row, tr) =>
                  OVERRIDE_LABELS[text(row.action)]
                    ? tr(OVERRIDE_LABELS[text(row.action)])
                    : text(row.action),
              ],
              ['Used', 'used'],
              moneyColumn('Amount', 'amount'),
            ]}
          />
          <p>
            {t('Line and cart voids')}: {text(result.data.voids.events)} ·{' '}
            {moneyText(result.data.voids.amount)}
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
