import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Workspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { creditPolicyLabel } from '../sales/credit';
import { createPartner, editPartner } from './forms';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(async () => ({})),
}));

type Spec = {
  fields: { name: string; defaultValue?: string }[];
  run: (values: Record<string, string>, key: string) => Promise<unknown>;
};

/** A workspace whose user holds `roles` (ADMIN implies every role), capturing the form it opens. */
function workspace(...roles: string[]) {
  const opened: Spec[] = [];
  const ws = {
    can: (...wanted: string[]) => roles.includes('ADMIN') || wanted.some((r) => roles.includes(r)),
    openForm: (spec: Spec) => opened.push(spec),
  } as unknown as Workspace;
  return { ws, form: () => opened[0] };
}

const names = (spec: Spec) => spec.fields.map((f) => f.name);
const customer = {
  id: 'c1',
  type: 'CUSTOMER',
  name: 'Acme Foods',
  payment_days: 30,
  credit_limit: '250000.000000',
  active: true,
};

describe('EP-1c credit limit on the partner forms', () => {
  beforeEach(() => vi.mocked(request).mockClear());

  it('shows the credit limit to finance and administrators only', () => {
    for (const roles of [['FINANCE'], ['ADMIN']]) {
      const { ws, form } = workspace(...roles);
      createPartner(ws, 'CUSTOMER');
      expect(names(form())).toContain('creditLimit');
    }
    for (const roles of [['SALES'], ['PLANNER']]) {
      const { ws, form } = workspace(...roles);
      createPartner(ws, 'CUSTOMER');
      expect(names(form())).not.toContain('creditLimit');
    }
  });

  it('creates a customer without a limit for the sales role', async () => {
    const { ws, form } = workspace('SALES');
    createPartner(ws, 'CUSTOMER');
    await form().run({ name: 'Beta Stores', paymentDays: '30' }, 'k1');
    expect(vi.mocked(request).mock.calls[0][1]).toMatchObject({ name: 'Beta Stores', creditLimit: null });
  });

  it('resends the current limit unchanged when the sales role edits a customer', async () => {
    const { ws, form } = workspace('SALES');
    editPartner(ws, customer);
    await form().run({ name: 'Acme Foods Ltd', paymentDays: '45', active: 'true' }, 'k2');
    expect(vi.mocked(request).mock.calls[0][0]).toBe('/partners/c1');
    expect(vi.mocked(request).mock.calls[0][1]).toMatchObject({
      name: 'Acme Foods Ltd',
      creditLimit: '250000.000000',
      active: true,
    });
  });

  it('lets finance change or clear the limit from the form', async () => {
    const { ws, form } = workspace('ADMIN');
    editPartner(ws, customer);
    expect(form().fields.find((f) => f.name === 'creditLimit')?.defaultValue).toBe('250000');
    await form().run({ name: 'Acme Foods', paymentDays: '30', creditLimit: '', active: 'true' }, 'k3');
    expect(vi.mocked(request).mock.calls[0][1]).toMatchObject({ creditLimit: null });
  });

  it('labels the tenant credit policies', () => {
    expect(creditPolicyLabel('WARN')).toBe('Warn only');
    expect(creditPolicyLabel('BLOCK_CONFIRM')).toBe('Block confirmation');
    expect(creditPolicyLabel('BLOCK_DISPATCH')).toBe('Block confirmation and dispatch');
    expect(creditPolicyLabel(undefined)).toBe('Warn only');
  });
});
