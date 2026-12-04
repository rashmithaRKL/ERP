import { request, token } from '../../lib/api';
import type { RequestError, Session } from '../../lib/api';
import type { QueueJob, QueueOwner } from './store';

const QUEUEABLE = /^\/(?:operations\/[A-Za-z0-9_-]+\/report|inventory\/counts\/[A-Za-z0-9_-]+\/entries)$/;
const SIGN_IN_CODES = new Set([
  'QUEUED_SESSION_REQUIRED',
  'PASSWORD_CHANGE_REQUIRED',
  'MFA_REQUIRED',
  'MFA_SETUP_REQUIRED',
]);

export function isQueueablePath(path: string) {
  return QUEUEABLE.test(path);
}

function classify(error: unknown): never {
  if (error instanceof Error) {
    const failure: RequestError = error;
    if (failure.status === 401 || SIGN_IN_CODES.has(failure.code ?? '')) {
      throw Object.assign(error, { kind: 'sign-in' });
    }
    if (error instanceof SyntaxError) {
      throw Object.assign(new Error('The server did not confirm the write.'), { status: 502 });
    }
  }
  throw error;
}

/** Refresh authority and CSRF without attempting a demo login, even when the active account has changed. */
export async function verifyQueueSession(owner: QueueOwner, signal?: AbortSignal) {
  try {
    const user = await request<Session>('/auth/me', undefined, undefined, { signal });
    if (
      !user ||
      user.kind === 'OPERATOR' ||
      user.id !== owner.userId ||
      user.tenant.id !== owner.tenantId ||
      user.mfaPending ||
      user.mfaSetupRequired ||
      user.mustChangePassword
    ) {
      throw Object.assign(new Error('Sign in with the account that saved this write.'), { kind: 'sign-in' });
    }
    await token(signal);
  } catch (error) {
    classify(error);
  }
}

export async function sendQueuedWrite(job: QueueJob, signal?: AbortSignal): Promise<unknown> {
  if (!isQueueablePath(job.path)) {
    throw Object.assign(new Error('This action cannot be sent from the write queue.'), { status: 400 });
  }
  try {
    return await request(job.path, undefined, job.key, {
      signal,
      serializedBody: job.body,
      refreshSessionOnError: false,
      headers: {
        'X-Dex-Queue-Tenant': encodeURIComponent(job.owner.tenantId),
        'X-Dex-Queue-User': encodeURIComponent(job.owner.userId),
      },
    });
  } catch (error) {
    classify(error);
  }
}
