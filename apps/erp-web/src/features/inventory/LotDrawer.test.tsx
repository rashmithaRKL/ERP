import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToReadableStream } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import type { User } from '../../lib/api';
import { LocaleProvider } from '../i18n/LocaleProvider';
import { MotionProvider } from '../../motion/motion';
import { INVENTORY } from './api';
import { LotDrawer } from './LotDrawer';

const detail = {
  lot: {
    number: 'LOT-RAW-0001',
    item: 'PET resin',
    sku: 'RM-001',
    warehouse: 'Raw material warehouse',
    warehouse_code: 'RAW',
    status: 'RELEASED',
    quantity: 10,
    reserved: 0,
    available: 10,
    uom: 'kg',
    source_type: 'OPENING',
  },
  movements: [],
  transferredTo: [],
  inspections: [],
};

function admin(modules: string[]): User {
  return {
    id: 'admin',
    name: 'Company administrator',
    email: 'admin@example.test',
    role: 'ADMIN',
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

/** Server-renders the drawer, with the company-wide workspace when `user` is given (V37 scoped inventory has none). */
async function render(scoped: boolean, user?: User) {
  const client = new QueryClient();
  client.setQueryData([INVENTORY, scoped ? 'scoped-lot' : 'lot', '/inventory/lots/lot-1'], detail);
  const drawer = <LotDrawer id="lot-1" scoped={scoped} onClose={() => {}} onOpen={() => {}} />;
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <MotionProvider>
          <LocaleProvider>
            {user ? <WorkspaceProvider value={{ user } as Workspace}>{drawer}</WorkspaceProvider> : drawer}
          </LocaleProvider>
        </MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  await stream.allReady;
  return {
    html: await new Response(stream).text(),
    queryKeys: client
      .getQueryCache()
      .getAll()
      .map((query) => query.queryKey[0]),
  };
}

describe('lot drawer across the V37 scoped inventory and V42 plans', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} }));
  afterEach(() => vi.unstubAllGlobals());

  it('opens in the scoped inventory, which has no company-wide workspace, without quality or traceability', async () => {
    const { html, queryKeys } = await render(true);
    expect(html).toContain('LOT-RAW-0001');
    expect(html).not.toContain('Trace genealogy');
    expect(html).not.toContain('Unit cost');
    expect(queryKeys).toEqual([INVENTORY]);
  });

  it('leaves out traceability and the quality request when the plan has no QUALITY module', async () => {
    const { html, queryKeys } = await render(false, admin(['CORE']));
    expect(html).toContain('Unit cost');
    expect(html).not.toContain('Trace genealogy');
    expect(queryKeys).toEqual([INVENTORY]);
  });

  it('shows traceability when the plan includes QUALITY', async () => {
    const { html } = await render(false, admin(['CORE', 'QUALITY']));
    expect(html).toContain('Trace genealogy');
  });
});
