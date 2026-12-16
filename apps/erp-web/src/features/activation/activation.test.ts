import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request, token } from '../../lib/api';
import type { RequestError } from '../../lib/api';
import {
  activationUrl,
  checkActivation,
  clearActivationHash,
  formatExpiry,
  parseActivationHash,
  phaseAfterCheck,
  submitActivation,
} from './activation';
import type { ActivationDetails } from './activation';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
  token: vi.fn(),
}));

const details: ActivationDetails = {
  email: 'owner@aroma.example',
  workspaceName: 'Cafe Aroma',
  expiresAt: '2026-12-17T04:30:00Z',
};

function failure(status: number, code?: string, message = 'Request failed'): RequestError {
  return Object.assign(new Error(message), { status, code });
}

describe('activation link fragment', () => {
  it('reads the token from #token=', () => {
    expect(parseActivationHash('#token=AbC-123_xyz')).toBe('AbC-123_xyz');
    expect(parseActivationHash('token=AbC')).toBe('AbC');
    expect(parseActivationHash('#lang=si&token=AbC%2B1')).toBe('AbC+1');
  });

  it('rejects a missing, empty, malformed or oversized token', () => {
    expect(parseActivationHash('')).toBeNull();
    expect(parseActivationHash('#')).toBeNull();
    expect(parseActivationHash('#token=')).toBeNull();
    expect(parseActivationHash('#tokens=abc')).toBeNull();
    expect(parseActivationHash('#token=%E0%A4%A')).toBeNull();
    expect(parseActivationHash('#token=a%20b')).toBeNull();
    expect(parseActivationHash(`#token=${'a'.repeat(513)}`)).toBeNull();
  });

  it('removes the fragment from the address bar and keeps the history state', () => {
    const replaceState = vi.fn();
    const state = { usr: null, key: 'k1', idx: 0 };
    clearActivationHash(
      { hash: '#token=secret', pathname: '/activate', search: '?from=mail' },
      { replaceState, state },
    );
    expect(replaceState).toHaveBeenCalledWith(state, '', '/activate?from=mail');
    expect(JSON.stringify(replaceState.mock.calls)).not.toContain('secret');
  });

  it('leaves the history alone when there is no fragment', () => {
    const replaceState = vi.fn();
    clearActivationHash({ hash: '', pathname: '/activate', search: '' }, { replaceState, state: null });
    expect(replaceState).not.toHaveBeenCalled();
  });
});

describe('activation link for the operator', () => {
  it('builds the absolute link on this origin', () => {
    expect(activationUrl('/activate#token=abc', 'https://erp.example.test')).toBe(
      'https://erp.example.test/activate#token=abc',
    );
  });

  it('refuses a path that would leave this origin', () => {
    expect(activationUrl('https://evil.example/activate#token=abc', 'https://erp.example.test')).toBeNull();
    expect(activationUrl('//evil.example/activate', 'https://erp.example.test')).toBeNull();
    expect(activationUrl('activate#token=abc', 'https://erp.example.test')).toBeNull();
  });

  it('formats the expiry as a date and time, or a dash', () => {
    const shown = formatExpiry('en-LK', '2026-12-17T04:30:00Z', 'Asia/Colombo');
    expect(shown).toContain('2026');
    expect(shown).toContain('17');
    expect(shown).toMatch(/10[:.]00/);
    expect(formatExpiry('en-LK', 'not a date')).toBe('—');
    expect(formatExpiry('en-LK', '')).toBe('—');
  });
});

describe('activation requests', () => {
  beforeEach(() => {
    vi.mocked(request).mockReset();
    vi.mocked(token).mockReset();
  });

  it('checks the token without a session refresh and returns the details', async () => {
    vi.mocked(request).mockResolvedValueOnce(details);
    const outcome = await checkActivation('tok');
    expect(outcome).toEqual({ kind: 'ready', details });
    expect(phaseAfterCheck(outcome)).toEqual({ name: 'ready', details });
    const [url, body, key, options] = vi.mocked(request).mock.calls[0];
    expect(url).toBe('/auth/activation/check');
    expect(body).toEqual({ token: 'tok' });
    expect(key).toBeUndefined();
    expect(options).toMatchObject({ refreshSessionOnError: false });
  });

  it('maps ACTIVATION_INVALID, 429 and other failures', async () => {
    vi.mocked(request).mockRejectedValueOnce(failure(400, 'ACTIVATION_INVALID'));
    expect(await checkActivation('tok')).toEqual({ kind: 'invalid' });
    vi.mocked(request).mockRejectedValueOnce(failure(429));
    expect(await checkActivation('tok')).toEqual({ kind: 'rate-limited' });
    vi.mocked(request).mockRejectedValueOnce(failure(503, undefined, 'The server is unavailable.'));
    const outcome = await checkActivation('tok');
    expect(outcome).toEqual({ kind: 'error', message: 'The server is unavailable.' });
    expect(phaseAfterCheck(outcome)).toEqual({ name: 'unavailable', message: 'The server is unavailable.' });
    expect(phaseAfterCheck({ kind: 'invalid' })).toEqual({ name: 'invalid' });
    expect(phaseAfterCheck({ kind: 'rate-limited' })).toEqual({ name: 'rate-limited' });
  });

  it('rethrows when the check was cancelled', async () => {
    const controller = new AbortController();
    controller.abort();
    vi.mocked(request).mockRejectedValueOnce(new DOMException('Aborted', 'AbortError'));
    await expect(checkActivation('tok', controller.signal)).rejects.toThrow('Aborted');
  });

  it('submits the token and the new password, and reports success on 204', async () => {
    vi.mocked(request).mockResolvedValueOnce(undefined);
    expect(await submitActivation('tok', 'a long enough passphrase')).toEqual({ kind: 'done' });
    const [url, body, , options] = vi.mocked(request).mock.calls[0];
    expect(url).toBe('/auth/activation');
    expect(body).toEqual({ token: 'tok', password: 'a long enough passphrase' });
    expect(options).toMatchObject({ refreshSessionOnError: false });
  });

  it('reports a used or expired link, a policy refusal and the rate limit', async () => {
    vi.mocked(request).mockRejectedValueOnce(failure(400, 'ACTIVATION_INVALID'));
    expect(await submitActivation('tok', 'x'.repeat(16))).toEqual({ kind: 'invalid' });
    vi.mocked(request).mockRejectedValueOnce(
      failure(400, undefined, 'Your password cannot be your email address'),
    );
    expect(await submitActivation('tok', 'x'.repeat(16))).toEqual({
      kind: 'rejected',
      message: 'Your password cannot be your email address',
    });
    vi.mocked(request).mockRejectedValueOnce(failure(429, undefined, 'Too many requests'));
    expect(await submitActivation('tok', 'x'.repeat(16))).toEqual({ kind: 'rate-limited' });
  });

  it('renews the session token and retries a check refused with a bare 403', async () => {
    vi.mocked(request).mockRejectedValueOnce(failure(403)).mockResolvedValueOnce(details);
    const outcome = await checkActivation('tok');
    expect(outcome).toEqual({ kind: 'ready', details });
    expect(token).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('renews the session token and retries a submission refused with a bare 403', async () => {
    vi.mocked(request).mockRejectedValueOnce(failure(403)).mockResolvedValueOnce(undefined);
    expect(await submitActivation('tok', 'x'.repeat(16))).toEqual({ kind: 'done' });
    expect(token).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('after a repeated 403 asks to reopen the original link instead of calling it invalid', async () => {
    vi.mocked(request).mockRejectedValue(failure(403));
    const check = await checkActivation('tok');
    expect(check).toEqual({ kind: 'session-expired' });
    expect(phaseAfterCheck(check)).toEqual({ name: 'session-expired' });
    const submit = await submitActivation('tok', 'x'.repeat(16));
    expect(submit).toMatchObject({ kind: 'rejected' });
    expect((submit as { message: string }).message).toContain('reopen the original link');
    expect(request).toHaveBeenCalledTimes(4);
  });

  it('does not retry a 403 that carries ACTIVATION_INVALID', async () => {
    vi.mocked(request).mockRejectedValueOnce(failure(403, 'ACTIVATION_INVALID'));
    expect(await checkActivation('tok')).toEqual({ kind: 'invalid' });
    expect(token).not.toHaveBeenCalled();
  });
});
