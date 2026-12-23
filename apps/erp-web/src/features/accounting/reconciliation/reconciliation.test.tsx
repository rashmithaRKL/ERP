import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToReadableStream } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { WorkspaceProvider } from '../../../app/workspace';
import type { Workspace } from '../../../app/workspace';
import type { State, User } from '../../../lib/api';
import { MotionProvider } from '../../../motion/motion';
import AccountingPage from '../../../pages/AccountingPage';
import { LocaleProvider } from '../../i18n/LocaleProvider';
import { ACCOUNTING } from '../api';
import {
  canReconcile,
  coverageNotes,
  figure,
  referenceEntry,
  referencePage,
  scopeLabel,
  signedFigure,
} from './api';
import type { DailyReconciliation, ReconLine } from './api';
import { ReconciliationDrawer } from './ReconciliationDrawer';
import ReconciliationTab from './ReconciliationTab';

const tillCash: ReconLine = {
  section: 'POS',
  code: 'POS_TILL_CASH',
  title: 'Till cash movements against the till cash account',
  basis: 'DAY',
  unit: 'LKR',
  scope: {
    type: 'REGISTER',
    id: 'reg-1',
    code: 'T1',
    name: 'Front counter',
    warehouse: 'Main store',
    site: null,
  },
  accounts: ['POS_CASH'],
  source: 1300,
  ledger: 1250,
  difference: 50,
  flagged: true,
  detail: 'Cash sales, returns, floats and drops of the day.',
  references: [
    { type: 'POS_SALE', number: 'POS-0001', entry_id: 'entry-1', date: '2026-12-22' },
    { type: 'UNMATCHED_ENTRY', number: 'JE-0042', entry_id: 'entry-2', date: '2026-12-22' },
  ],
  reference_count: 25,
  link: { path: '/pos?tab=sessions', label: 'Open till sessions' },
};
const receivables: ReconLine = {
  section: 'CONTROL',
  code: 'AR_CONTROL',
  title: 'Customer open items against receivables',
  basis: 'BALANCE',
  unit: 'LKR',
  scope: { type: 'WORKSPACE' },
  accounts: ['ACCOUNTS_RECEIVABLE', 'CUSTOMER_ADVANCES'],
  source: 98765.4,
  ledger: 98765.4,
  difference: 0,
  flagged: false,
  detail: '',
  references: [],
  reference_count: 0,
  link: { path: '/receivables?tab=balances', label: 'Open customer balances' },
};
const lots: ReconLine = {
  section: 'STOCK',
  code: 'STOCK_LOT_BALANCES',
  title: 'Lots checked against lots matching the stock ledger',
  basis: 'LIVE',
  unit: 'COUNT',
  scope: { type: 'WORKSPACE' },
  accounts: [],
  source: 12,
  ledger: 11,
  difference: 1,
  flagged: true,
  detail: 'Each lot must match the stock ledger in both quantity and value.',
  references: [{ type: 'LOT', number: 'LOT-RAW-0007', entry_id: null, date: null }],
  reference_count: 1,
  link: { path: '/inventory?tab=ledger', label: 'Open the stock ledger' },
};

const report: DailyReconciliation = {
  date: '2026-12-22',
  today: '2026-12-23',
  workspace: { id: 'company', name: 'Example Manufacturing', currency: 'LKR' },
  summary: { lines: 3, flagged: 2, balanced: false },
  coverage: { stock_balances: 'NO_HISTORICAL_SNAPSHOT', provider_settlements: 'UNAVAILABLE' },
  sections: [
    { code: 'POS', title: 'Point of sale', flagged: 1, lines: [tillCash] },
    { code: 'BANK_CASH', title: 'Bank and cash', flagged: 0, lines: [] },
    { code: 'CONTROL', title: 'Receivables and payables', flagged: 0, lines: [receivables] },
    { code: 'STOCK', title: 'Stock', flagged: 1, lines: [lots] },
    { code: 'TAX', title: 'Tax', flagged: 0, lines: [] },
  ],
};
const quiet: DailyReconciliation = {
  ...report,
  summary: { lines: 0, flagged: 0, balanced: true },
  coverage: { stock_balances: 'LIVE', provider_settlements: 'UNAVAILABLE' },
  sections: report.sections.map((section) => ({ ...section, flagged: 0, lines: [] })),
};

function person(role: string, modules: string[] = ['CORE', 'FINANCE']): User {
  return {
    id: role.toLowerCase(),
    name: role,
    email: `${role.toLowerCase()}@example.test`,
    role,
    tenant: { id: 'company', name: 'Example Manufacturing', demo: false },
    entitlements: {
      plan: { code: 'TEST', name: 'Test plan' },
      modules,
      seatLimit: null,
      seatsUsed: null,
      trialEndsOn: null,
      trialDaysLeft: null,
      readOnly: false,
      status: 'ACTIVE',
    },
  };
}
const canOf =
  (user: User) =>
  (...roles: string[]) =>
    user.role === 'ADMIN' || roles.includes(user.role);

type Seed = { data?: DailyReconciliation; error?: Error; day?: string; state?: Partial<State> };

async function render(user: User, node: ReactNode, seed: Seed = {}, url = '/accounting?tab=reconciliation') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false } } });
  const key = [ACCOUNTING, 'reconciliation', seed.day ?? ''];
  if (seed.data) client.setQueryData(key, seed.data);
  if (seed.error)
    client
      .getQueryCache()
      .build(client, { queryKey: key })
      .setState({ status: 'error', error: seed.error, fetchStatus: 'idle' });
  const workspace = {
    user,
    can: canOf(user),
    data: { accounting: {}, banking: {}, ...seed.state } as unknown as State,
  };
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[url]}>
        <MotionProvider>
          <LocaleProvider>
            <WorkspaceProvider value={workspace as unknown as Workspace}>{node}</WorkspaceProvider>
          </LocaleProvider>
        </MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  await stream.allReady;
  return {
    html: await new Response(stream).text(),
    keys: client
      .getQueryCache()
      .getAll()
      .map((query) => query.queryKey.join('/')),
  };
}

const tab = <ReconciliationTab onOpenJournal={() => {}} />;

describe('MB-27f daily reconciliation view', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} }));
  afterEach(() => vi.unstubAllGlobals());

  it('summarises the checks and shows each subledger total against its ledger control', async () => {
    const { html } = await render(person('FINANCE'), tab, { data: report });
    expect(html).toContain('Reconciliation summary');
    expect(html).toContain('With a difference');
    expect(html).toContain('Needs review');
    expect(html).toContain('Point of sale');
    expect(html).toContain('1 of 1 with a difference');
    expect(html).toContain('Receivables and payables');
    expect(html).toContain('1 balanced');
    // Sections without lines are left out.
    expect(html).not.toContain('Bank and cash');
    expect(html).not.toContain('>Tax<');
    expect(html).toContain('Till T1 · Front counter · Main store');
    expect(html).toContain('Rs. 1,300');
    expect(html).toContain('Rs. 1,250');
    expect(html).toContain('+Rs. 50');
    expect(html).toContain('Rs. 98,765.4');
    expect(html).toContain('>difference<');
    expect(html).toContain('>balanced<');
    expect(html).toContain('25 documents');
    expect(html).toContain('Lot balances and serial units are only kept live');
    expect(html).toContain('provider settlements are not compared yet');
    // The date picker shows the report's day and stops at the server's today.
    expect(html).toContain('value="2026-12-22"');
    expect(html).toContain('max="2026-12-23"');
  });

  it('reports a quiet day as nothing to reconcile, without coverage noise for today', async () => {
    const { html } = await render(person('ADMIN'), tab, { data: quiet });
    expect(html).toContain('Nothing to reconcile on');
    expect(html).toContain('Nothing to check');
    expect(html).not.toContain('Lot balances and serial units are only kept live');
  });

  it('shows loading while the report is on its way and the error with a retry', async () => {
    expect((await render(person('FINANCE'), tab)).html).toContain('Loading…');
    const { html } = await render(person('FINANCE'), tab, { error: new Error('Choose a date up to today') });
    expect(html).toContain('Choose a date up to today');
    expect(html).toContain('Try again');
  });

  it('asks for the day from the URL', async () => {
    const { keys } = await render(
      person('FINANCE'),
      tab,
      { data: report, day: '2026-12-22' },
      '/accounting?tab=reconciliation&day=2026-12-22',
    );
    expect(keys).toContain(`${ACCOUNTING}/reconciliation/2026-12-22`);
  });

  it('is for FINANCE and ADMIN on a plan with Finance and accounting', async () => {
    for (const role of ['PLANNER', 'WAREHOUSE', 'CASHIER']) {
      const { html, keys } = await render(person(role), tab, { data: report });
      expect(html).toContain('Reconciliation requires finance access');
      expect(html).not.toContain('Reconciliation summary');
      expect(keys).toEqual([`${ACCOUNTING}/reconciliation/`]);
    }
    const noFinance = await render(person('ADMIN', ['CORE', 'POS']), tab, { data: report });
    expect(noFinance.html).toContain('Reconciliation requires finance access');
    expect(canReconcile(person('FINANCE'), canOf(person('FINANCE')))).toBe(true);
    expect(canReconcile(person('ADMIN'), canOf(person('ADMIN')))).toBe(true);
    expect(canReconcile(person('SALES'), canOf(person('SALES')))).toBe(false);
  });

  it('adds the Daily reconciliation tab to the Accounting page', async () => {
    const { html } = await render(person('FINANCE'), <AccountingPage />, { data: report });
    expect(html).toContain('Daily reconciliation');
    expect(html).toContain('Reconciliation summary');
    expect(html).not.toContain('tab-count');
  });

  it("badges the tab with yesterday's checks that have a difference", async () => {
    const state = {
      reconciliation: {
        date: '2026-12-22',
        lines: 30,
        flagged: 3,
        balanced: false,
        flagged_sections: ['STOCK'],
      },
    };
    const { html } = await render(person('FINANCE'), <AccountingPage />, { data: report, state });
    expect(html).toMatch(
      /Daily reconciliation<\/span><span class="tab-count">3<\/span>|Daily reconciliation.{0,80}tab-count">3</,
    );
  });
});

describe('MB-27f reconciliation drawer', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} }));
  afterEach(() => vi.unstubAllGlobals());

  const drawer = (line: ReconLine) => (
    <ReconciliationDrawer line={line} day="2026-12-22" onClose={() => {}} onOpenEntry={() => {}} />
  );

  it('lists the differing documents with links to their pages and journal entries', async () => {
    const { html } = await render(person('FINANCE'), drawer(tillCash));
    expect(html).toContain('Till cash movements against the till cash account');
    expect(html).toContain('Documents to review');
    expect(html).toContain('Showing the first 2 of 25 documents');
    expect(html).toContain('POS-0001');
    expect(html).toContain('href="/pos?tab=receipts"');
    expect(html).toContain('Journal entry without a document');
    expect(html).toContain('Open the journal entry of JE-0042');
    expect(html).toContain('POS_CASH');
    expect(html).toContain('href="/pos?tab=sessions"');
    expect(html).toContain('Open till sessions');
  });

  it('names counts as checked and matching items', async () => {
    const { html } = await render(person('FINANCE'), drawer(lots));
    expect(html).toContain('Checked');
    expect(html).toContain('Matching');
    expect(html).toContain('LOT-RAW-0007');
    expect(html).toContain('href="/inventory?tab=lots"');
    expect(html).not.toContain('Open the journal entry');
  });

  it('lists the named parts of the subledger figure', async () => {
    const ageing: ReconLine = {
      ...receivables,
      code: 'AR_AGEING',
      components: [
        { label: 'Not yet due', amount: 60000 },
        { label: '1–30 days', amount: 38765.4 },
      ],
    };
    const { html } = await render(person('FINANCE'), drawer(ageing));
    expect(html).toContain('Parts of the subledger figure');
    expect(html).toContain('Not yet due');
    expect(html).toContain('Rs. 38,765.4');
  });

  it('says there is nothing to review for a balanced check', async () => {
    const { html } = await render(person('FINANCE'), drawer(receivables));
    expect(html).toContain('Nothing to review: the two sides agree.');
    expect(html).toContain('Open customer balances');
  });
});

describe('MB-27f reconciliation helpers', () => {
  it('formats amounts in the workspace currency and counts as numbers', () => {
    expect(figure(tillCash, 1250)).toBe('Rs. 1,250');
    expect(figure({ ...tillCash, unit: 'USD' }, 12.5)).toBe('USD 12.5');
    expect(figure(lots, 12)).toBe('12');
    expect(signedFigure(tillCash, -50)).toBe('−Rs. 50');
    expect(signedFigure(tillCash, 0)).toBe('Rs. 0');
  });

  it('maps reference types to their document pages, falling back to the line page', () => {
    const page = (type: string) => referencePage({ type, number: 'X', entry_id: null, date: null }, tillCash);
    expect(page('POS_SESSION')).toBe('/pos?tab=sessions');
    expect(page('CUSTOMER_REFUND')).toBe('/receivables?tab=refunds');
    expect(page('CUSTOMER_RECEIPT_REVERSAL')).toBe('/receivables?tab=receipts');
    expect(page('SUPPLIER_PAYMENT')).toBe('/payables?tab=payments');
    expect(page('SUPPLIER_REFUND_REVERSAL')).toBe('/payables?tab=refunds');
    expect(page('UNMATCHED_ENTRY')).toBeNull();
    expect(page('SOMETHING_NEW')).toBe('/pos?tab=sessions');
    expect(page('SERIAL_UNIT')).toBe('/inventory?tab=serials');
  });

  it('opens the exact record when the page has a deep link and the reference carries its id', () => {
    const page = (type: string, document_id: string | null = 'doc-1') =>
      referencePage({ type, number: 'X', entry_id: null, date: null, document_id }, tillCash);
    expect(page('POS_SESSION')).toBe('/pos?tab=sessions&shift=doc-1');
    expect(page('POS_SALE')).toBe('/pos?tab=receipts');
    expect(page('POS_CASH_IN')).toBe('/pos?tab=sessions');
    expect(page('CUSTOMER_RECEIPT_REVERSAL')).toBe('/receivables?tab=receipts&receipt=doc-1');
    expect(page('CUSTOMER_REFUND')).toBe('/receivables?tab=refunds&refund=doc-1');
    expect(page('CUSTOMER_INVOICE')).toBe('/receivables?invoice=doc-1');
    expect(page('CUSTOMER_CREDIT_NOTE')).toBe('/receivables?tab=credit-notes&credit=doc-1');
    expect(page('SUPPLIER_PAYMENT')).toBe('/payables?tab=payments&payment=doc-1');
    expect(page('SUPPLIER_REFUND_REVERSAL')).toBe('/payables?tab=refunds&refund=doc-1');
    expect(page('SUPPLIER_INVOICE')).toBe('/payables?invoice=doc-1');
    expect(page('SUPPLIER_DEBIT_NOTE')).toBe('/payables?tab=debit-notes');
    expect(page('LOT')).toBe('/inventory?tab=lots');
    expect(page('JOURNAL_ENTRY')).toBeNull();
    expect(page('STOCK_REFERENCE', null)).toBe('/pos?tab=sessions');
    expect(page('CUSTOMER_INVOICE', 'a b')).toBe('/receivables?invoice=a%20b');
    expect(
      referenceEntry({
        type: 'JOURNAL_ENTRY',
        number: 'JV-1',
        entry_id: null,
        date: null,
        document_id: 'e-9',
      }),
    ).toBe('e-9');
    expect(
      referenceEntry({ type: 'LOT', number: 'L', entry_id: null, date: null, document_id: 'lot-1' }),
    ).toBeNull();
  });

  it('labels scopes and coverage', () => {
    expect(scopeLabel({ type: 'ACCOUNT', code: 'BANK', name: 'Bank current account', bank: null })).toBe(
      'BANK · Bank current account',
    );
    expect(scopeLabel({ type: 'WORKSPACE' })).toBe('Whole workspace');
    expect(scopeLabel(null)).toBe('');
    expect(coverageNotes(report)).toHaveLength(2);
    expect(coverageNotes({ ...report, coverage: { stock_balances: 'LIVE' } })).toEqual([]);
  });
});
