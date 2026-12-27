import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Check, KeyRound, LoaderCircle, LogOut, RotateCcw, ShieldCheck, Users } from 'lucide-react';
import { Badge, Overlay } from '../components';
import '../features/admin/admin.css';
import {
  OFFLINE_QUEUE_SESSION_ENDING,
  OFFLINE_QUEUE_SESSION_RESUMED,
} from '../features/offline/OfflineQueueProvider';
import { request } from '../lib/api';
import type { User } from '../lib/api';
import { endBrowserSession } from '../lib/browserStorage';
import { AccountSecurity } from '../features/account/AccountSecurity';
import { LanguageSwitcher } from '../features/i18n/LanguageSwitcher';
import { BuildVersion } from './BuildVersion';
import type { AuthConfig } from './DemoAccounts';
import { OPERATOR_PATH } from './session';
import { signOut } from './signOut';
import { useLocale } from '../features/i18n/LocaleProvider';

/** Where a demo persona starts: the scoped inventory (V37), the operator console (V42) or the overview. */
function personaHome(role: string) {
  if (role === 'scoped') return '/inventory';
  if (role === 'cashier') return '/pos';
  return role === 'platform' ? OPERATOR_PATH : '/';
}

/**
 * Avatar menu: the signed-in user, the demo persona switcher, password change, two-step sign-in, sign-out (to the
 * sign-in page, also in the demo, which can restart its session separately) and the server build (MB-14a).
 */
export function ProfileDialog({
  user,
  onChangePassword,
  onTwoStep,
  onClose,
}: {
  user: User;
  onChangePassword: () => void;
  onTwoStep: () => void;
  onClose: () => void;
}) {
  const { t } = useLocale();
  const [pending, setPending] = useState<'' | 'switch' | 'restart' | 'sign-out'>('');
  const [error, setError] = useState('');
  const scopedPersona = user.email === 'demo.scoped@dexlanka.test';
  // V42: the trial workspace is not a demo tenant, so its persona asks the server whether this is a demo build. The
  // switch shows only while the server has it open (a sample client workspace such as Choice Of Collection never jumps out).
  const trialPersona = user.email === 'demo.trial@dexlanka.test';
  const config = useQuery({
    queryKey: ['auth-config'],
    queryFn: () => request<AuthConfig>('/auth/config'),
    enabled: !!user.tenant.demo || trialPersona,
    staleTime: Infinity,
  });
  const demo = !!config.data?.demo && !!config.data.demoPersonas;
  const demoRole = scopedPersona ? 'scoped' : trialPersona ? 'trial' : user.role.toLowerCase();
  async function openSession(role?: string) {
    if (pending) return;
    setPending(role ? 'switch' : 'restart');
    setError('');
    window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_ENDING));
    try {
      await request(role ? `/auth/demo?role=${encodeURIComponent(role)}` : '/auth/logout', {});
      // MB-1f: the previous account's browser data does not follow a sign-out or a persona switch.
      endBrowserSession(user);
      // Bootstrap afresh after a persona change so queries from the previous account cannot be reused.
      window.location.replace(role ? personaHome(role) : window.location.href);
    } catch (e) {
      window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_RESUMED));
      setError((e as Error).message);
      setPending('');
    }
  }
  async function leave() {
    if (pending) return;
    setPending('sign-out');
    setError('');
    try {
      await signOut(user);
    } catch (e) {
      setError((e as Error).message);
      setPending('');
    }
  }
  return (
    <Overlay
      title={t('Your workspace profile')}
      subtitle={user.email}
      onClose={() => {
        if (!pending) onClose();
      }}
    >
      <div className="profile-body">
        <div className="profile-person">
          <span className="avatar large">
            {user.name
              .split(' ')
              .map((s) => s[0])
              .slice(0, 2)
              .join('')}
          </span>
          <div>
            <strong>{user.name}</strong>
            <Badge value={user.role} />
          </div>
        </div>
        {demo && (
          <>
            <h3>{t('Explore the demo')}</h3>
            <p className="muted">
              {user.publicDemo
                ? t('Choose a role to explore its workspace.')
                : t(
                    'Demo-only role switching. Use a different planner or administrator to approve an order you created.',
                  )}
            </p>
            <div className="role-options">
              {[
                { role: 'admin', name: 'Nimal Perera', title: t('Company administrator') },
                { role: 'planner', name: 'Dilini Fernando', title: t('Production planner') },
                { role: 'warehouse', name: 'Amal Jayasinghe', title: t('Warehouse manager') },
                { role: 'scoped', name: 'Nimashi Wijesinghe', title: t('Warehouse access by assignment') },
                { role: 'operator', name: 'Kasun Silva', title: t('Machine operator') },
                { role: 'quality', name: 'Tharushi Senanayake', title: t('Quality officer') },
                { role: 'maintenance', name: 'Ruwan Wickramasinghe', title: t('Maintenance technician') },
                { role: 'finance', name: 'Sanduni Rajapaksa', title: t('Accountant') },
                { role: 'hr', name: 'Anjali Gunawardena', title: t('HR officer') },
                { role: 'cashier', name: 'Ishara Gunawardena', title: t('Cashier') },
                { role: 'platform', name: 'Super admin', title: t('Platform operator console') },
                { role: 'trial', name: 'Trial workspace', title: t('Trial workspace administrator') },
              ]
                .filter(
                  (r) => !user.publicDemo || !['admin', 'platform', 'trial', 'hr', 'scoped'].includes(r.role),
                )
                .map((r) => (
                  <button key={r.role} disabled={!!pending} onClick={() => void openSession(r.role)}>
                    <Users size={17} />
                    <span>
                      <strong>{r.name}</strong>
                      <small>{r.title}</small>
                    </span>
                    {demoRole === r.role && <Check size={17} />}
                  </button>
                ))}
            </div>
          </>
        )}
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <h3>{t('settings.language')}</h3>
        <LanguageSwitcher />
        {!user.publicDemo && <AccountSecurity user={user} />}
        <div className="profile-actions">
          {!user.publicDemo && (
            <>
              <button className="button secondary" disabled={!!pending} onClick={onChangePassword}>
                <KeyRound size={15} />
                {t('Change password')}
              </button>
              <button className="button secondary" disabled={!!pending} onClick={onTwoStep}>
                <ShieldCheck size={15} />
                {user.mfaEnabled ? t('Two-step sign-in · on') : t('Two-step sign-in')}
              </button>
            </>
          )}
          {demo && (
            <button className="button secondary" disabled={!!pending} onClick={() => void openSession()}>
              {pending === 'restart' ? <LoaderCircle className="spin" size={15} /> : <RotateCcw size={15} />}
              {t('Restart demo session')}
            </button>
          )}
          <button className="button primary" disabled={!!pending} onClick={() => void leave()}>
            {pending === 'sign-out' ? <LoaderCircle className="spin" size={15} /> : <LogOut size={15} />}
            {t('Sign out')}
          </button>
        </div>
        <BuildVersion />
      </div>
    </Overlay>
  );
}
