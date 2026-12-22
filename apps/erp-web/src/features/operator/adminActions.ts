import type { AdminActionCode, ClientAdmin } from './api';

/** MB-0i client-administrator commands, which ones apply to an account and how the confirmation words them. */
export type AdminActionText = {
  code: AdminActionCode;
  label: string;
  title: string;
  confirm: string;
  destructive: boolean;
  message: (client: string, admin: string) => string;
};

const actions: AdminActionText[] = [
  {
    code: 'activation-link',
    label: 'New activation link',
    title: 'Issue a new activation link',
    confirm: 'Issue new link',
    destructive: false,
    message: (client, admin) =>
      `${admin} at ${client} gets a new one-time activation link. Any link issued earlier stops working immediately.`,
  },
  {
    code: 'unlock',
    label: 'Unlock',
    title: 'Unlock sign-in',
    confirm: 'Unlock',
    destructive: false,
    message: (client, admin) =>
      `${admin} at ${client} can try to sign in again. Unlock only after confirming the failed attempts were theirs.`,
  },
  {
    code: 'reset-password',
    label: 'Reset password',
    title: 'Force a password reset',
    confirm: 'Reset password',
    destructive: true,
    message: (client, admin) =>
      `${admin} at ${client} is signed out everywhere and must set a new password through a one-time activation link before signing in again.`,
  },
  {
    code: 'reset-mfa',
    label: 'Reset two-step',
    title: 'Reset two-step sign-in',
    confirm: 'Reset two-step sign-in',
    destructive: true,
    message: (client, admin) =>
      `${admin} at ${client} loses their authenticator app and recovery codes, is signed out and must set up two-step sign-in again. Do this only after verifying who is asking.`,
  },
  {
    code: 'disable',
    label: 'Disable',
    title: 'Disable administrator',
    confirm: 'Disable administrator',
    destructive: true,
    message: (client, admin) =>
      `${admin} at ${client} is signed out everywhere and cannot sign in until enabled again. Their records stay.`,
  },
  {
    code: 'enable',
    label: 'Enable',
    title: 'Enable administrator',
    confirm: 'Enable administrator',
    destructive: false,
    message: (client, admin) => `${admin} at ${client} can sign in again.`,
  },
];

export function availableActions(admin: ClientAdmin) {
  const enabled = admin.status !== 'DISABLED';
  return actions.filter((action) => {
    switch (action.code) {
      case 'activation-link':
        return admin.status === 'PENDING_ACTIVATION';
      case 'unlock':
        return enabled && admin.locked;
      case 'reset-password':
        return admin.status === 'ACTIVE';
      case 'reset-mfa':
        return enabled && admin.mfaEnabled;
      case 'disable':
        return enabled;
      case 'enable':
        return !enabled;
    }
  });
}

/** Status words for the admin table: always text, never colour alone. */
export function adminStatus(admin: ClientAdmin) {
  return admin.status !== 'DISABLED' && admin.locked ? 'LOCKED' : admin.status;
}
