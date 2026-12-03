import type { Session } from '../lib/api';

export function sessionSurface(user: Session | null | undefined) {
  if (!user) return 'login';
  if (user.mfaPending) return 'challenge';
  if (user.mustChangePassword) return 'password';
  if (user.mfaSetupRequired) return 'setup';
  return user.kind === 'OPERATOR' ? 'operator' : 'workspace';
}

/** A different principal or an account gate must discard the previous surface and its cached records. */
export function sessionScope(user: Session | null | undefined) {
  return user
    ? JSON.stringify([sessionSurface(user), user.kind ?? 'TENANT', user.tenant.id, user.id, user.role])
    : '';
}
