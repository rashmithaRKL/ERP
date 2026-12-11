import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Landmark, Pencil, Plus, Upload } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, fmt, money, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { QueryState } from '../inventory/shared';
import { FINANCE_ROLES } from '../accounting/api';
import { BankAccountDialog } from './BankAccountDialog';
import { ImportWizard } from './ImportWizard';
import { ImportsView } from './ImportsView';
import { MatchingWorkspace } from './MatchingWorkspace';
import { ReconciliationDrawer } from './ReconciliationDrawer';
import { ReconciliationsView } from './ReconciliationsView';
import { REC_STATUS, bankLabel, toneClass, useBankAccount, useBankAccounts, useWriteBlock } from './api';
import type { BankAccount } from './api';
import './banking.css';

const VIEWS = [
  { value: 'match', label: 'Matching' },
  { value: 'reconciliations', label: 'Reconciliations' },
  { value: 'imports', label: 'Imports' },
];

/**
 * Accounting → Bank reconciliation (V80, FINANCE and ADMIN act; everything is read-only while the workspace is
 * read-only). `?bankAccount=<id>` selects an account, `?bankView=match|reconciliations|imports` its view and
 * `?reconciliation=<id>` opens a reconciliation.
 */
export default function BankReconciliationTab() {
  const { can } = useWorkspace();
  const blocked = useWriteBlock();
  const writable = can(...FINANCE_ROLES) && !blocked;
  const [params, update] = useUrlParams();
  const accounts = useBankAccounts();
  const items = accounts.data?.items ?? [];
  const selected = params.get('bankAccount') || items.find((a) => a.active)?.id || items[0]?.id || '';
  const view = VIEWS.some((v) => v.value === params.get('bankView')) ? params.get('bankView')! : 'match';
  const reconciliation = params.get('reconciliation');
  const [dialog, setDialog] = useState<'register' | 'edit' | 'import'>();

  return (
    <QueryState pending={accounts.isPending} error={accounts.error} retry={() => accounts.refetch()}>
      {blocked && (
        <div className="bank-note" role="note">
          {blocked}
        </div>
      )}
      <div className="inv-toolbar">
        <div className="inv-filters">
          <strong className="bank-heading">
            <Landmark size={16} /> Bank accounts
          </strong>
        </div>
        <div className="inv-actions">
          <button
            type="button"
            className="button secondary small"
            disabled={!writable}
            title={blocked}
            onClick={() => setDialog('register')}
          >
            <Plus size={14} /> Register bank account
          </button>
        </div>
      </div>
      {items.length === 0 ? (
        <Empty
          title="No bank accounts registered"
          body="Register the bank ledger account (BANK or another bank account) with its opening reconciled balance to import statements and reconcile."
        />
      ) : (
        <>
          <Table
            compact
            label="Bank accounts"
            rows={items}
            onRow={(row) => update({ bankAccount: row.id, bankView: null })}
            columns={[
              {
                label: 'Bank account',
                render: (row) => (
                  <div className="cell-stack">
                    <strong>
                      {row.id === selected && <span className="bank-selected" aria-label="Selected" />}
                      {bankLabel(row)}
                    </strong>
                    <span>
                      {text(row.account_code)} · {text(row.account_name)}
                      {row.active ? '' : ' · inactive'}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Last reconciled',
                render: (row) => (
                  <div className="cell-stack">
                    <span>{row.last_reconciled ? date(row.last_reconciled) : 'Never'}</span>
                    {(row as BankAccount).stale && (
                      <span className="badge amber">
                        <i />
                        {fmt(row.days_since_reconciled)} days ago
                      </span>
                    )}
                  </div>
                ),
              },
              { label: 'Unmatched lines', render: (row) => fmt(row.unmatched_lines) },
              {
                label: 'In progress',
                render: (row) =>
                  row.open_reconciliation ? (
                    <span className={toneClass(REC_STATUS[text(row.open_status)]?.tone ?? 'gray')}>
                      <i />
                      {text(row.open_reconciliation)} · {REC_STATUS[text(row.open_status)]?.label}
                    </span>
                  ) : (
                    '—'
                  ),
              },
              {
                label: 'Book balance today',
                render: (row) => <span className="acc-amount">{money(row.book_balance)}</span>,
              },
            ]}
          />
          {selected && (
            <AccountView
              key={selected}
              id={selected}
              view={view}
              writable={writable}
              blocked={blocked}
              onView={(v) => update({ bankView: v === 'match' ? null : v })}
              onEdit={() => setDialog('edit')}
              onImport={() => setDialog('import')}
              onOpen={(id) => update({ reconciliation: id })}
            />
          )}
        </>
      )}
      <AnimatePresence>
        {dialog === 'register' && (
          <BankAccountDialog
            onClose={() => setDialog(undefined)}
            onSaved={(id) => update({ bankAccount: id, bankView: null })}
          />
        )}
        {dialog === 'edit' && selected && (
          <BankAccountDialog id={selected} onClose={() => setDialog(undefined)} />
        )}
        {dialog === 'import' && selected && (
          <ImportWizard accountId={selected} onClose={() => setDialog(undefined)} />
        )}
        {reconciliation && (
          <ReconciliationDrawer
            key={reconciliation}
            id={reconciliation}
            writable={writable}
            onClose={() => update({ reconciliation: null })}
          />
        )}
      </AnimatePresence>
    </QueryState>
  );
}

function AccountView({
  id,
  view,
  writable,
  blocked,
  onView,
  onEdit,
  onImport,
  onOpen,
}: {
  id: string;
  view: string;
  writable: boolean;
  blocked?: string;
  onView: (view: string) => void;
  onEdit: () => void;
  onImport: () => void;
  onOpen: (id: string) => void;
}) {
  const account = useBankAccount(id);
  const a = account.data;
  return (
    <section className="bank-account" aria-label="Selected bank account">
      <QueryState pending={account.isPending} error={account.error} retry={() => account.refetch()}>
        {a && (
          <>
            <div className="bank-account-head">
              <div>
                <h3>{bankLabel(a)}</h3>
                <p>
                  {a.accountCode} · {a.accountName} · {a.currency} · opening {money(a.openingBalance)} on{' '}
                  {date(a.openingDate)}
                  {a.lastReconciled ? ` · reconciled to ${date(a.lastReconciled)}` : ' · not reconciled yet'}
                </p>
              </div>
              <div className="inv-actions">
                <button
                  type="button"
                  className="button secondary small"
                  disabled={!writable}
                  title={blocked}
                  onClick={onEdit}
                >
                  <Pencil size={14} /> Edit
                </button>
                <button
                  type="button"
                  className="button primary small"
                  disabled={!writable || !a.active}
                  title={blocked}
                  onClick={onImport}
                >
                  <Upload size={14} /> Import statement
                </button>
              </div>
            </div>
            <div className="acc-tb-totals" aria-label="Today's reconciliation figures">
              <div>
                <span>Book balance</span>
                <strong>{money(a.today.bookBalance)}</strong>
              </div>
              <div>
                <span>Statement balance</span>
                <strong>{money(a.today.statementBalance)}</strong>
              </div>
              <div>
                <span>Outstanding deposits</span>
                <strong>{money(a.today.outstandingDeposits)}</strong>
              </div>
              <div>
                <span>Unpresented payments</span>
                <strong>{money(a.today.unpresentedPayments)}</strong>
              </div>
              <div>
                <span>Unrecorded items</span>
                <strong>{money(a.today.unrecordedItems)}</strong>
              </div>
              <div>
                <span>Difference</span>
                <strong className={Number(a.today.difference) ? 'acc-attention' : undefined}>
                  {money(a.today.difference)}
                </strong>
              </div>
            </div>
          </>
        )}
      </QueryState>
      <Tabs label="Bank account views" compact items={VIEWS} value={view} onChange={onView} />
      {view === 'match' && <MatchingWorkspace accountId={id} writable={writable} />}
      {view === 'reconciliations' && (
        <ReconciliationsView accountId={id} writable={writable} onOpen={onOpen} />
      )}
      {view === 'imports' && <ImportsView accountId={id} writable={writable} />}
    </section>
  );
}
