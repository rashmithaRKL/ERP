import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Empty, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { date, money, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import type { CursorPage } from '../lists/cursorPage';
import { ACCOUNTING, accountLabel } from './api';
import { EntryDialog } from './EntryDialog';
import {
  DateField,
  STATEMENTS,
  StatementActions,
  printStatement,
  statementDate,
  useStatementRange,
} from './StatementTabs';

type CashBook = CursorPage & {
  account: Row;
  company: { name: string };
  from: string;
  to: string;
  opening: Value;
  carried: Value;
  receipts: Value;
  payments: Value;
  closing: Value;
};

const path = `${STATEMENTS}/cash-book`;
const summary = [
  ['Opening', 'opening'],
  ['Receipts', 'receipts'],
  ['Payments', 'payments'],
  ['Closing', 'closing'],
] as const;

export function CashBookTab({ onOpenJournal }: { onOpenJournal: (id: string) => void }) {
  const { from, to, params, update } = useStatementRange();
  const [entry, setEntry] = useState<string>();
  const accounts = useQuery({
    queryKey: [ACCOUNTING, 'cash-accounts'],
    queryFn: () => request<{ items: Row[]; defaultId: string | null }>(`${STATEMENTS}/cash-accounts`),
  });
  const account = params.get('cashAccount') || accounts.data?.defaultId || '';
  const pickerAccounts = accounts.data?.items ?? [];
  const valid = from <= to && pickerAccounts.some((row) => row.id === account);
  const paged = useCursorPage([ACCOUNTING, 'cash-book'], path, { account, from, to }, 50, valid);
  const data = paged.query.data as CashBook | undefined;
  const query = new URLSearchParams({ account, from, to });

  function printPage() {
    if (!data) return;
    printStatement(
      'Cash book',
      `${data.company.name} · ${accountLabel(data.account)} · ${statementDate(data.from)} – ${statementDate(data.to)} · Page ${paged.page}`,
      ['Date', 'Document', 'Description', 'Receipt', 'Payment', 'Balance'],
      [
        ['', '', 'Balance brought forward', '', '', money(data.carried)],
        ...data.items.map((row) => [
          date(row.posting_date),
          text(row.document ?? row.reference),
          text(row.description),
          money(row.receipt),
          money(row.payment),
          money(row.balance),
        ]),
        ...summary.map(([label, key]) => ['', '', `Period ${label.toLowerCase()}`, '', '', money(data[key])]),
      ],
    );
  }

  return (
    <QueryState pending={accounts.isPending} error={accounts.error} retry={() => accounts.refetch()}>
      {pickerAccounts.length > 0 ? (
        <>
          <div className="inv-toolbar">
            <div className="inv-filters">
              <label className="inv-date">
                Account
                <select value={account} onChange={(e) => update({ cashAccount: e.target.value })}>
                  {!pickerAccounts.some((row) => row.id === account) && (
                    <option value={account}>Choose an account</option>
                  )}
                  {pickerAccounts.map((row) => (
                    <option key={row.id} value={row.id}>
                      {accountLabel(row)}
                    </option>
                  ))}
                </select>
              </label>
              <DateField label="From" value={from} max={to} onChange={(value) => update({ from: value })} />
              <DateField label="To" value={to} min={from} onChange={(value) => update({ to: value })} />
            </div>
            <StatementActions
              path={path}
              query={query}
              disabled={!valid || !data || paged.query.isPlaceholderData}
              onPrint={printPage}
              printLabel="Print page"
            />
          </div>
          {!valid ? (
            <Empty title="Choose an account and a valid date range" />
          ) : (
            <PageState paged={paged}>
              {data && (
                <div className="acc-tb-totals" aria-label="Cash book balances">
                  {summary.map(([label, key]) => (
                    <div key={key}>
                      <span>{label}</span>
                      <strong>{money(data[key])}</strong>
                    </div>
                  ))}
                </div>
              )}
              {paged.rows.length > 0 ? (
                <Table
                  compact
                  label="Cash book movements"
                  pageSize={50}
                  rows={paged.rows}
                  onRow={(row) => setEntry(text(row.entry_id))}
                  columns={[
                    { label: 'Posting date', render: (row) => date(row.posting_date) },
                    {
                      label: 'Document',
                      render: (row) => (
                        <div className="cell-stack">
                          <strong>{text(row.document ?? row.reference) || 'Journal entry'}</strong>
                          <span>
                            {[row.reference, row.document_reference, row.party]
                              .map(text)
                              .filter(Boolean)
                              .join(' · ')}
                          </span>
                        </div>
                      ),
                    },
                    { label: 'Description', render: (row) => text(row.description) },
                    {
                      label: 'Receipt',
                      render: (row) => <span className="acc-amount">{money(row.receipt)}</span>,
                    },
                    {
                      label: 'Payment',
                      render: (row) => <span className="acc-amount">{money(row.payment)}</span>,
                    },
                    {
                      label: 'Balance',
                      render: (row) => <span className="acc-amount">{money(row.balance)}</span>,
                    },
                  ]}
                />
              ) : (
                <Empty title="No cash movements in this range" />
              )}
              <PageFooter paged={paged} label="movements" />
            </PageState>
          )}
          <AnimatePresence>
            {entry && (
              <EntryDialog
                key={entry}
                id={entry}
                onClose={() => setEntry(undefined)}
                onOpenJournal={(id) => {
                  setEntry(undefined);
                  onOpenJournal(id);
                }}
              />
            )}
          </AnimatePresence>
        </>
      ) : (
        <Empty title="No bank or cash accounts" />
      )}
    </QueryState>
  );
}
