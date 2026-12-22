import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import type { RequestError } from '../../lib/api';
import { operatorApi, operatorRequest } from './api';
import { setStepUpPrompt, STEP_UP_CANCELLED, withStepUp } from './stepUp';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

/** The V114 refusal as `request` throws it (API.md: 401 problem+json with `code` and `stepUpValidMinutes`). */
function stepUpRequired(minutes: unknown = 5): RequestError {
  const error: RequestError = new Error('Confirm your password and authenticator code to continue');
  error.status = 401;
  error.code = 'STEP_UP_REQUIRED';
  error.problem = {
    type: 'about:blank',
    title: 'Unauthorized',
    status: 401,
    detail: 'Confirm your password and authenticator code to continue',
    code: 'STEP_UP_REQUIRED',
    message: 'Confirm your password and authenticator code to continue',
    stepUpValidMinutes: minutes,
    requestId: 'r-1',
  };
  return error;
}

describe('operator step-up (MB-0i)', () => {
  let remove: () => void = () => {};
  beforeEach(() => vi.mocked(request).mockReset());
  afterEach(() => remove());

  it('asks once, then repeats the original request once with the same body and idempotency key', async () => {
    const prompt = vi.fn().mockResolvedValue(true);
    remove = setStepUpPrompt(prompt);
    vi.mocked(request).mockRejectedValueOnce(stepUpRequired()).mockResolvedValueOnce({ id: 'w1' });
    const result = await operatorRequest('/operator/workspaces/w1/suspend', { reason: 'Unpaid' }, 'key-1');
    expect(result).toEqual({ id: 'w1' });
    expect(prompt).toHaveBeenCalledTimes(1);
    expect(prompt).toHaveBeenCalledWith({ validMinutes: 5 });
    expect(vi.mocked(request).mock.calls).toEqual([
      ['/operator/workspaces/w1/suspend', { reason: 'Unpaid' }, 'key-1'],
      ['/operator/workspaces/w1/suspend', { reason: 'Unpaid' }, 'key-1'],
    ]);
  });

  it('repeats a command sent without a key with the key of the refused request', async () => {
    remove = setStepUpPrompt(vi.fn().mockResolvedValue(true));
    vi.mocked(request).mockRejectedValueOnce(stepUpRequired()).mockResolvedValueOnce({ id: 'w1' });
    await operatorRequest('/operator/workspaces/w1/suspend', { reason: 'Unpaid' });
    const [first, second] = vi.mocked(request).mock.calls;
    expect(first[2]).toEqual(expect.any(String));
    expect(second[2]).toBe(first[2]);
  });

  it('tells the dialog how long the confirmation lasts, with the V114 default when absent', async () => {
    const prompt = vi.fn().mockResolvedValue(false);
    remove = setStepUpPrompt(prompt);
    await expect(withStepUp(() => Promise.reject(stepUpRequired(10)))).rejects.toMatchObject({
      code: STEP_UP_CANCELLED,
    });
    await expect(withStepUp(() => Promise.reject(stepUpRequired('soon')))).rejects.toMatchObject({
      code: STEP_UP_CANCELLED,
    });
    expect(prompt.mock.calls).toEqual([[{ validMinutes: 10 }], [{ validMinutes: 5 }]]);
  });

  it('"Stay signed in" calls the keep-alive route with CSRF only and never asks for a step-up', async () => {
    const session = {
      startedAt: '2026-12-22T08:00:00Z',
      expiresAt: '2026-12-22T16:00:00Z',
      idleTimeoutMinutes: 15,
      stepUpUntil: null,
    };
    vi.mocked(request).mockResolvedValueOnce({ session });
    await expect(operatorApi.keepAlive()).resolves.toEqual(session);
    expect(vi.mocked(request).mock.calls).toEqual([
      ['/operator/session/keep-alive', {}, undefined, { idempotencyKey: false }],
    ]);
  });

  it('does not retry when the operator cancels', async () => {
    remove = setStepUpPrompt(() => Promise.resolve(false));
    const run = vi.fn().mockRejectedValue(stepUpRequired());
    await expect(withStepUp(run)).rejects.toMatchObject({ code: STEP_UP_CANCELLED });
    expect(run).toHaveBeenCalledTimes(1);
  });

  it('retries only once: a second STEP_UP_REQUIRED is returned, not prompted again', async () => {
    const prompt = vi.fn().mockResolvedValue(true);
    remove = setStepUpPrompt(prompt);
    const run = vi.fn().mockRejectedValue(stepUpRequired());
    await expect(withStepUp(run)).rejects.toMatchObject({ code: 'STEP_UP_REQUIRED' });
    expect(run).toHaveBeenCalledTimes(2);
    expect(prompt).toHaveBeenCalledTimes(1);
  });

  it('shares one prompt between requests refused at the same time', async () => {
    let confirm: (ok: boolean) => void = () => {};
    const prompt = vi.fn(() => new Promise<boolean>((resolve) => (confirm = resolve)));
    remove = setStepUpPrompt(prompt);
    const a = vi.fn().mockRejectedValueOnce(stepUpRequired()).mockResolvedValueOnce('a');
    const b = vi.fn().mockRejectedValueOnce(stepUpRequired()).mockResolvedValueOnce('b');
    const both = Promise.all([withStepUp(a), withStepUp(b)]);
    await vi.waitFor(() => expect(a).toHaveBeenCalledTimes(1));
    await vi.waitFor(() => expect(b).toHaveBeenCalledTimes(1));
    confirm(true);
    await expect(both).resolves.toEqual(['a', 'b']);
    expect(prompt).toHaveBeenCalledTimes(1);
  });

  it('passes other errors through without asking', async () => {
    const prompt = vi.fn().mockResolvedValue(true);
    remove = setStepUpPrompt(prompt);
    const conflict: RequestError = Object.assign(new Error('Stale'), { status: 409, code: 'STALE_REVISION' });
    const signedOut: RequestError = Object.assign(new Error('Please sign in'), {
      status: 401,
      code: 'OPERATOR_SESSION_ENDED',
    });
    await expect(withStepUp(() => Promise.reject(conflict))).rejects.toBe(conflict);
    await expect(withStepUp(() => Promise.reject(signedOut))).rejects.toBe(signedOut);
    expect(prompt).not.toHaveBeenCalled();
  });

  it('without a registered dialog the refusal is returned as is', async () => {
    const error = stepUpRequired();
    await expect(withStepUp(() => Promise.reject(error))).rejects.toBe(error);
  });
});
