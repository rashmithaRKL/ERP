import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToReadableStream } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import type { User } from '../../lib/api';
import { MotionProvider } from '../../motion/motion';
import { snapshotLine, snapshotOf } from '../documents/snapshotFixture';
import type { DocumentSnapshot } from '../documents/snapshot';
import { LocaleProvider } from '../i18n/LocaleProvider';
import { RECEIVABLES } from './api';
import type { InvoiceDetail } from './api';
import { InvoiceDrawer } from './InvoiceDrawer';

const sales: User = {
  id: 'sales',
  name: 'Sales officer',
  email: 'sales@example.test',
  role: 'SALES',
  tenant: { id: 'company', name: 'Renamed company', demo: false },
};

/** The live customer in the shared state was renamed and moved after the invoice posted. */
const liveState = {
  company: { name: 'Renamed company', currency: 'LKR' },
  partners: [{ id: 'cust-1', name: 'Renamed customer', billing_address: 'New road', tax_id: 'TIN-NEW' }],
};

function detail(status: string, snapshot: DocumentSnapshot | null): InvoiceDetail {
  return {
    invoice: {
      id: 'inv-1',
      number: status === 'DRAFT' ? 'Draft' : 'INV-000123',
      status,
      customer_id: 'cust-1',
      // What a live read of the customer carries today.
      customer: 'Renamed customer',
      billing_address: 'New road',
      customer_tax_id: 'TIN-NEW',
      invoice_date: '2026-12-01',
      due_date: '2026-12-31',
      payment_days: 30,
      net_amount: 1000,
      tax_amount: 180,
      gross_amount: 1180,
      open_amount: status === 'DRAFT' ? 0 : 1180,
    },
    lines: [
      {
        id: 'line-1',
        kind: 'CHARGE',
        description: 'Freight',
        quantity: 1,
        unit: 'ea',
        unit_price: 1000,
        net_amount: 1000,
        tax_amount: 180,
        gross_amount: 1180,
        tax_code: 'VAT-NEW',
      },
    ],
    taxes: [],
    creditNotes: [],
    allocations: [],
    returns: [],
    journal: [],
    activity: [],
    snapshot,
  };
}

async function render(data: InvoiceDetail) {
  const client = new QueryClient();
  client.setQueryData([RECEIVABLES, 'invoice', 'inv-1'], data);
  const workspace = {
    user: sales,
    data: liveState,
    can: (...roles: string[]) => roles.includes('SALES'),
    notify: () => {},
    refresh: async () => {},
  } as unknown as Workspace;
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <MotionProvider>
          <LocaleProvider>
            <WorkspaceProvider value={workspace}>
              <InvoiceDrawer id="inv-1" onClose={() => {}} onOpenCredit={() => {}} onOpenReceipt={() => {}} />
            </WorkspaceProvider>
          </LocaleProvider>
        </MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  await stream.allReady;
  return new Response(stream).text();
}

const posted = snapshotOf({
  party_name: 'Ceylon Foods Ltd',
  billing_address: '12 Galle Road, Colombo 03',
  tax_id: '114567890-7000',
  lines: [{ ...snapshotLine, line_id: 'line-1', tax_code: 'VAT18', tax_rate: 18 }],
});

describe('customer invoice drawer with V100 snapshots', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} }));
  afterEach(() => vi.unstubAllGlobals());

  it('shows a posted invoice as posted although the live customer and tax code changed', async () => {
    const html = await render(detail('POSTED', posted));
    for (const value of ['Ceylon Foods Ltd', '12 Galle Road, Colombo 03', '114567890-7000', 'VAT18 · 18 %'])
      expect(html).toContain(value);
    for (const value of ['Renamed customer', 'New road', 'TIN-NEW', 'VAT-NEW'])
      expect(html).not.toContain(value);
    expect(html).not.toContain('doc-snapshot-note');
  });

  it('says when the customer changed since posting', async () => {
    const html = await render(detail('POSTED', { ...posted, party_changed: true }));
    expect(html).toContain('Customer details have changed since this document was posted');
  });

  it('flags a backfilled snapshot with a plain note', async () => {
    const html = await render(
      detail('PAID', { ...posted, snapshot_source: 'BACKFILL', captured_at: '2026-12-18T03:00:00Z' }),
    );
    expect(html).toContain('doc-snapshot-note');
    expect(html).toContain('Posted before document details were stored');
    expect(html).toContain('as of 18 Dec 2026');
  });

  it('keeps live customer details on a draft, which has no snapshot', async () => {
    const html = await render(detail('DRAFT', null));
    for (const value of ['Renamed customer', 'New road', 'TIN-NEW', 'VAT-NEW']) expect(html).toContain(value);
    expect(html).not.toContain('Ceylon Foods Ltd');
    expect(html).not.toContain('doc-snapshot-note');
  });
});
