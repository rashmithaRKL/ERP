import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request, token } from '../../lib/api';
import { isQueueablePath, sendQueuedWrite, verifyQueueSession } from './transport';
import type { QueueJob } from './store';

vi.mock('../../lib/api', () => ({ request: vi.fn(), token: vi.fn() }));

const requestMock = vi.mocked(request);
const tokenMock = vi.mocked(token);
const owner = { tenantId: 'tenant-1', userId: 'user-1' };
const tenantSession = { kind: 'TENANT', id: 'user-1', tenant: { id: 'tenant-1' }, role: 'PLANNER' };
const job: QueueJob = {
  id: 7,
  owner,
  key: 'saved-offline',
  path: '/operations/op-1/report',
  body: '{"goodQty":2}',
  label: 'Operation report',
  createdAt: 1,
  state: 'pending',
};

beforeEach(() => {
  requestMock.mockReset();
  tokenMock.mockReset();
});

describe('queued write identity check (MB-1f)', () => {
  it('lets the account that saved the write refresh its CSRF token', async () => {
    requestMock.mockResolvedValue(tenantSession);
    await expect(verifyQueueSession(owner)).resolves.toBeUndefined();
    expect(tokenMock).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['another user in the same workspace', { ...tenantSession, id: 'user-2' }],
    ['the same user ID in another workspace', { ...tenantSession, tenant: { id: 'tenant-2' } }],
    ['a platform operator', { ...tenantSession, kind: 'OPERATOR', tenant: { id: null } }],
    ['an account still at the two-step code', { ...tenantSession, mfaPending: true }],
    ['an account that must set up two-step sign-in', { ...tenantSession, mfaSetupRequired: true }],
    ['an account that must change its password', { ...tenantSession, mustChangePassword: true }],
    ['no session', null],
  ])('holds the write for sign-in when the session is %s', async (_name, session) => {
    requestMock.mockResolvedValue(session);
    await expect(verifyQueueSession(owner)).rejects.toMatchObject({ kind: 'sign-in' });
    expect(tokenMock).not.toHaveBeenCalled();
  });

  it('treats a 401 as sign-in and a network failure as offline', async () => {
    requestMock.mockRejectedValueOnce(Object.assign(new Error('Unauthorized'), { status: 401 }));
    await expect(verifyQueueSession(owner)).rejects.toMatchObject({ kind: 'sign-in' });
    requestMock.mockRejectedValueOnce(new TypeError('Failed to fetch'));
    await expect(verifyQueueSession(owner)).rejects.not.toMatchObject({ kind: 'sign-in' });
  });

  it('sends the saved body under its own key with the owner it was saved for, and nothing else', async () => {
    requestMock.mockResolvedValue({ accepted: true });
    await expect(sendQueuedWrite(job)).resolves.toEqual({ accepted: true });
    expect(requestMock).toHaveBeenCalledWith(job.path, undefined, 'saved-offline', {
      signal: undefined,
      serializedBody: job.body,
      refreshSessionOnError: false,
      headers: { 'X-Dex-Queue-Tenant': 'tenant-1', 'X-Dex-Queue-User': 'user-1' },
    });
  });

  it('never sends a path outside the queueable commands', async () => {
    expect(isQueueablePath('/pos/sales')).toBe(false);
    await expect(sendQueuedWrite({ ...job, path: '/pos/sales' })).rejects.toMatchObject({ status: 400 });
    expect(requestMock).not.toHaveBeenCalled();
  });
});
