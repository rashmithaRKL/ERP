import { lazy, Suspense } from 'react';
import { AnimatePresence } from 'motion/react';
import { LoaderCircle } from 'lucide-react';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useStateData, useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import '../features/accounting/accounting.css';
import '../features/admin/admin.css';
import '../features/inventory/inventory.css';
import '../features/quality/quality.css';
import { CashBookTab } from '../features/accounting/CashBookTab';
import { PeriodCloseTab } from '../features/accounting/PeriodCloseTab';
import { StatementTab } from '../features/accounting/StatementTabs';
import { FINANCE_ROLES } from '../features/accounting/api';
import { ChartTab } from '../features/accounting/ChartTab';
import { JournalDrawer } from '../features/accounting/JournalDrawer';
import { JournalsTab } from '../features/accounting/JournalsTab';
import { LedgerDrawer } from '../features/accounting/LedgerDrawer';
import { TrialBalanceTab } from '../features/accounting/TrialBalanceTab';
import { hasModule } from '../features/subscription/modules';
import { fmt, num } from '../lib/format';
import { Tabs } from '../motion/motion';

// Reuse the Administration tabs, loaded on demand.
const PeriodsTab = lazy(() =>
  import('../features/admin/PeriodsTab').then((m) => ({ default: m.PeriodsTab })),
);

const TaxesTab = lazy(() => import('../features/tax/TaxesTab').then((m) => ({ default: m.TaxesTab })));

// V79: year-end close and annual statements, loaded on demand.
const YearEndTab = lazy(() =>
  import('../features/accounting/yearend/YearEndTab').then((m) => ({ default: m.YearEndTab })),
);
// V80: loaded on demand.
const BankReconciliationTab = lazy(() => import('../features/banking/BankReconciliationTab'));
// MB-27f: the daily subledger-to-ledger reconciliation.
const ReconciliationTab = lazy(() => import('../features/accounting/reconciliation/ReconciliationTab'));

const TABS: { value: string; label: string; module?: string }[] = [
  { value: 'chart', label: 'Chart of accounts' },
  { value: 'journals', label: 'Journals' },
  { value: 'trial-balance', label: 'Trial balance' },
  { value: 'periods', label: 'Periods' },
  { value: 'profit-and-loss', label: 'Profit & loss' },
  { value: 'balance-sheet', label: 'Balance sheet' },
  { value: 'cash-book', label: 'Cash book' },
  { value: 'bank-reconciliation', label: 'Bank reconciliation' },
  { value: 'reconciliation', label: 'Daily reconciliation', module: 'FINANCE' },
  { value: 'period-close', label: 'Period close' },
  { value: 'year-end', label: 'Year-end' },
  { value: 'taxes', label: 'Taxes' },
];
const loading = (
  <div className="panel inv-state" role="status">
    <LoaderCircle className="spin" size={20} />
    <span>Loading…</span>
  </div>
);

/**
 * Route `/accounting` (V24, FINANCE and ADMIN): chart of accounts with balances and the account ledger, manual journals
 * with independent approval and reversal, the trial balance and the accounting periods (`?tab=journals|trial-balance|
 * periods|bank-reconciliation|reconciliation`; `?journal=<id>` opens a journal, `?account=<id>` an account ledger).
 */
export default function AccountingPage() {
  const { can, user } = useWorkspace();
  const data = useStateData();
  const tabs = TABS.filter((t) => hasModule(user, t.module));
  const [tab] = useTabParam(
    tabs.map((t) => t.value),
    'chart',
  );
  const [params, update] = useUrlParams();
  const journal = params.get('journal');
  const account = params.get('account');
  const ledgerFrom = params.get('ledgerFrom') ?? '';
  const ledgerTo = params.get('ledgerTo') ?? '';
  const openLedger = (id: string, from: string, to: string) =>
    update({ account: id, ledgerFrom: from, ledgerTo: to });
  if (!can(...FINANCE_ROLES))
    return (
      <Empty
        title="Accounting requires a finance role"
        body="Ask your administrator for finance access to the general ledger."
      />
    );
  const a = data.accounting;
  const awaiting = num(a?.awaiting_approval);
  const mine = num(a?.awaiting_my_approval);
  const review = num(a?.needs_review);
  return (
    <>
      <div className="summary-strip">
        <div>
          <span>Awaiting your approval</span>
          <strong className={mine ? 'acc-attention' : undefined}>{fmt(mine)}</strong>
        </div>
        <div>
          <span>Awaiting approval (all)</span>
          <strong>{fmt(awaiting)}</strong>
        </div>
        <div>
          <span>Draft journals</span>
          <strong>{fmt(a?.drafts)}</strong>
        </div>
        <div>
          <span>Accounts to review</span>
          <strong className={review ? 'acc-attention' : undefined}>{fmt(review)}</strong>
        </div>
      </div>
      <Panel
        className={`inventory-panel acc-panel ${tab === 'periods' || tab === 'taxes' ? 'admin-tabbar' : ''}`}
      >
        <Tabs
          label="Accounting views"
          items={tabs.map((t) => ({
            ...t,
            count:
              t.value === 'journals' && awaiting
                ? awaiting
                : t.value === 'chart' && review
                  ? review
                  : t.value === 'bank-reconciliation' && num(data.banking?.unmatched_lines)
                    ? num(data.banking?.unmatched_lines)
                    : t.value === 'reconciliation' && num(data.reconciliation?.flagged)
                      ? num(data.reconciliation?.flagged)
                      : undefined,
          }))}
          value={tab}
          onChange={(next) => update({ tab: next === 'chart' ? null : next, day: null })}
        />
        {tab === 'chart' && <ChartTab onOpenAccount={(id) => update({ account: id })} />}
        {tab === 'journals' && <JournalsTab onOpen={(id) => update({ journal: id })} />}
        {tab === 'trial-balance' && <TrialBalanceTab onOpenAccount={(id) => update({ account: id })} />}
        {(tab === 'profit-and-loss' || tab === 'balance-sheet') && (
          <StatementTab key={tab} view={tab} onOpenAccount={openLedger} />
        )}
        {tab === 'cash-book' && <CashBookTab onOpenJournal={(id) => update({ journal: id })} />}
        {tab === 'period-close' && <PeriodCloseTab />}
        {tab === 'year-end' && (
          <Suspense fallback={loading}>
            <YearEndTab />
          </Suspense>
        )}
        {tab === 'bank-reconciliation' && (
          <Suspense fallback={loading}>
            <BankReconciliationTab />
          </Suspense>
        )}
        {tab === 'reconciliation' && (
          <Suspense fallback={loading}>
            <ReconciliationTab onOpenJournal={(id) => update({ journal: id })} />
          </Suspense>
        )}
      </Panel>
      {(tab === 'periods' || tab === 'taxes') && (
        <Suspense fallback={loading}>{tab === 'periods' ? <PeriodsTab /> : <TaxesTab />}</Suspense>
      )}
      <AnimatePresence>
        {account && (
          <LedgerDrawer
            key={`account-${account}-${ledgerFrom}-${ledgerTo}`}
            id={account}
            initialFrom={ledgerFrom}
            initialTo={ledgerTo}
            onClose={() => update({ account: null, ledgerFrom: null, ledgerTo: null })}
            onOpenJournal={(id) => update({ account: null, ledgerFrom: null, ledgerTo: null, journal: id })}
          />
        )}
        {journal && (
          <JournalDrawer key={`journal-${journal}`} id={journal} onClose={() => update({ journal: null })} />
        )}
      </AnimatePresence>
    </>
  );
}
