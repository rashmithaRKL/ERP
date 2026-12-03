import { describe, expect, it } from 'vitest';
import type { OperatorUser, User } from '../lib/api';
import { sessionScope, sessionSurface } from './session';

const tenant: User = {
  kind: 'TENANT',
  id: 'person',
  name: 'Workspace User',
  email: 'person@example.test',
  role: 'ADMIN',
  tenant: { id: 'trial-workspace' },
};
const operator: OperatorUser = {
  ...tenant,
  kind: 'OPERATOR',
  role: 'PLATFORM_OPERATOR',
  tenant: { id: null, name: 'the DexLanka platform', currency: null, demo: false },
};

describe('session surfaces', () => {
  it('keeps a ready operator out of the tenant workspace, even with the same account ID', () => {
    expect(sessionSurface(operator)).toBe('operator');
    expect(sessionSurface(tenant)).toBe('workspace');
    expect(sessionScope(operator)).not.toBe(sessionScope(tenant));
  });

  it('waits for account requirements before opening either surface', () => {
    for (const account of [tenant, operator]) {
      expect(sessionSurface({ ...account, mfaPending: true, mustChangePassword: true })).toBe('challenge');
      expect(sessionSurface({ ...account, mustChangePassword: true, mfaSetupRequired: true })).toBe(
        'password',
      );
      expect(sessionSurface({ ...account, mfaSetupRequired: true })).toBe('setup');
      expect(sessionScope({ ...account, mfaSetupRequired: true })).not.toBe(sessionScope(account));
    }
  });

  it('uses separate scopes for demo workspaces and keeps existing tenant sessions compatible', () => {
    expect(sessionSurface({ ...tenant, kind: undefined })).toBe('workspace');
    expect(sessionScope({ ...tenant, tenant: { id: 'main-workspace' } })).not.toBe(sessionScope(tenant));
    expect(sessionSurface(null)).toBe('login');
  });

  it('opens the scoped inventory for a warehouse-scoped account and discards caches when the scope changes', () => {
    const scoped = { ...tenant, role: 'WAREHOUSE', warehouseScoped: true };
    expect(sessionSurface(scoped)).toBe('scoped');
    expect(sessionSurface({ ...scoped, warehouseScoped: false })).toBe('workspace');
    expect(sessionScope(scoped)).not.toBe(sessionScope({ ...scoped, warehouseScoped: false }));
    // Account requirements still come first for a scoped account.
    expect(sessionSurface({ ...scoped, mfaPending: true })).toBe('challenge');
    expect(sessionSurface({ ...scoped, mustChangePassword: true })).toBe('password');
    expect(sessionSurface({ ...scoped, mfaSetupRequired: true })).toBe('setup');
  });
});
