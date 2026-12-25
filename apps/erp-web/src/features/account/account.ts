import { request } from '../../lib/api';
import type { RequestError, User } from '../../lib/api';

/**
 * V129 (MB-2a/2b/2c): one sign-in for every workspace of a person, one-time links (invitation, password reset, e-mail
 * verification) and the person's signed-in devices. Links carry their token in the fragment (`#token=…`), so it never
 * reaches a server log or a `Referer` header; pages read it once and clear the address bar
 * (`features/activation/activation.ts`).
 */
export const FORGOT_PASSWORD_PATH = '/forgot-password';
export const RESET_PASSWORD_PATH = '/reset-password';
export const VERIFY_EMAIL_PATH = '/verify-email';
export const INVITE_PATH = '/invite';
/** Pages that work without a session and must not start one (the invitation reads the session itself). */
export const ACCOUNT_LINK_PATHS = [FORGOT_PASSWORD_PATH, RESET_PASSWORD_PATH, VERIFY_EMAIL_PATH, INVITE_PATH];
export const LINK_INVALID = 'LINK_INVALID';
export const SIGN_IN_REQUIRED = 'SIGN_IN_REQUIRED';

/** A workspace this person belongs to (`/api/auth/me` `workspaces`). */
export type WorkspaceMembership = { id: string; name: string; role: string; current: boolean };

/** One registered sign-in of the person (`GET /api/auth/sessions`). */
export type SignInSession = {
  id: string;
  device: string;
  browser: string;
  place: string | null;
  address: string | null;
  workspace: string;
  method: 'PASSWORD' | 'DEMO' | 'INVITATION' | 'CONTINUED';
  signedInAt: string;
  lastActiveAt: string;
  expiresAt: string;
  current: boolean;
};
export type SessionList = { sessions: SignInSession[]; idleMinutes: number; absoluteHours: number };

/** `POST /api/auth/invitation/check`. */
export type InvitationDetails = {
  workspaceName: string;
  email: string;
  name: string | null;
  role: string;
  expiresAt: string;
  existingAccount: boolean;
  signedInAsInvitee: boolean;
};

/** The person's other workspaces, when there is more than one to choose from. */
export function otherWorkspaces(user: Pick<User, 'workspaces'>): WorkspaceMembership[] {
  const all = user.workspaces ?? [];
  return all.length > 1 ? all.filter((workspace) => !workspace.current) : [];
}

/** "This Mac · Brave · Colombo" style line for the device list. */
export function deviceLine(session: Pick<SignInSession, 'device' | 'browser' | 'place'>): string {
  return [session.device, session.browser, session.place].filter(Boolean).join(' · ');
}

/** The viewer's IANA time zone (sent with a sign-in so the device list can say where it was), or undefined. */
export function browserTimeZone(): string | undefined {
  try {
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    return zone && zone.length <= 64 ? zone : undefined;
  } catch {
    return undefined;
  }
}

/** Which way a failed link request went: unusable link, too many tries, or a message to show. */
export function linkProblem(error: unknown): 'invalid' | 'rate-limited' | 'sign-in' | 'other' {
  const { status, code } = (error ?? {}) as RequestError;
  if (code === LINK_INVALID) return 'invalid';
  if (code === SIGN_IN_REQUIRED) return 'sign-in';
  if (status === 429) return 'rate-limited';
  return 'other';
}

const quiet = { refreshSessionOnError: false } as const;

export function requestPasswordReset(email: string) {
  return request<{ status: string; message: string }>(
    '/auth/password-reset/request',
    { email },
    undefined,
    quiet,
  );
}

export function checkResetLink(token: string, signal?: AbortSignal) {
  return request<{ email: string; expiresAt: string }>('/auth/password-reset/check', { token }, undefined, {
    ...quiet,
    signal,
  });
}

export function resetPassword(token: string, password: string) {
  return request<{ status: string }>('/auth/password-reset', { token, password }, undefined, quiet);
}

export function verifyEmail(token: string) {
  return request<{ status: string }>('/auth/email-verification', { token }, undefined, quiet);
}

export function sendVerification() {
  return request<{ status: string }>('/auth/email-verification/send', {});
}

export function checkInvitation(token: string, signal?: AbortSignal) {
  return request<InvitationDetails>('/auth/invitation/check', { token }, undefined, { ...quiet, signal });
}

export function acceptInvitation(body: {
  token: string;
  name?: string;
  password?: string;
  timeZone?: string;
}) {
  return request<{ status: string; workspace: string; role: string }>(
    '/auth/invitation/accept',
    body,
    undefined,
    quiet,
  );
}

export function switchWorkspace(workspace: string) {
  return request<{ workspace: string; name: string; role: string }>('/auth/workspace', { workspace });
}

export function listSessions() {
  return request<SessionList>('/auth/sessions');
}

export function revokeSession(id: string) {
  return request<{ status: string }>(`/auth/sessions/${encodeURIComponent(id)}/revoke`, {});
}

export function revokeOtherSessions() {
  return request<{ status: string; ended: number }>('/auth/sessions/revoke-others', {});
}
