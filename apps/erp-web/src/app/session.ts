import type { Session } from '../lib/api';

/** The operator console's route (V42). */
export const OPERATOR_PATH = '/operator';

/**
 * The surface a session may open: an account requirement first (two-step code, forced password change, two-step
 * set-up), then the operator console (V42), the warehouse-scoped inventory (V37) or the company-wide workspace.
 */
export function sessionSurface(user: Session | null | undefined) {
  if (!user) return 'login';
  if (user.mfaPending) return 'challenge';
  if (user.mustChangePassword) return 'password';
  if (user.mfaSetupRequired) return 'setup';
  if (user.kind === 'OPERATOR') return 'operator';
  return user.warehouseScoped ? 'scoped' : 'workspace';
}

/**
 * A different principal, workspace, role, warehouse scope or account gate discards the previous surface and its
 * cached records.
 */
export function sessionScope(user: Session | null | undefined) {
  return user
    ? JSON.stringify([sessionSurface(user), user.kind ?? 'TENANT', user.tenant.id, user.id, user.role])
    : '';
}
