import { PrinterButton } from './printer/PrinterButton';
import { useState } from 'react';
import { LoaderCircle, Lock } from 'lucide-react';
import { SignOutButton } from '../../app/SignOutButton';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Session } from '../../lib/api';
import { endBrowserSession } from '../../lib/browserStorage';
import { OFFLINE_QUEUE_SESSION_ENDING, OFFLINE_QUEUE_SESSION_RESUMED } from '../offline/OfflineQueueProvider';
import { usePosTerminalStatus } from './terminalStatus';
import { useLocale } from '../i18n/LocaleProvider';

export function PosRegisterToolbar() {
  const { t } = useLocale();
  const { user } = useWorkspace();
  const status = usePosTerminalStatus();
  const [locking, setLocking] = useState(false);
  const [signOutError, setSignOutError] = useState('');
  const current = status.registers.some((register) => register.id === status.registerId)
    ? status.registerId
    : '';
  return (
    <div className="pos-toolbar pos-register-toolbar">
      <label className="pos-register-filter">
        {t('Register')}
        <select
          value={current}
          disabled={!status.online || status.registerLocked || !status.registers.length}
          title={
            status.registerLocked ? t('Finish the payment in progress before switching registers') : undefined
          }
          onChange={(event) => status.selectRegister(event.target.value)}
        >
          {!current && <option value="">{status.loading ? t('Loading…') : t('No register')}</option>}
          {status.registers.map((register) => (
            <option key={register.id} value={register.id}>
              {register.name}
            </option>
          ))}
        </select>
      </label>
      <span>
        {status.sessionOpen ? t('Shift owner') : t('Cashier')} <strong>{status.cashierName}</strong>
      </span>
      {status.businessDate && (
        <span>
          {t('Business date')} <strong>{status.businessDate}</strong>
        </span>
      )}
      {status.sessionStale && (
        <span
          className="badge amber"
          title={t('A POS manager must recover this shift before selling continues')}
        >
          {t('Earlier-day shift')}
        </span>
      )}
      {status.recoveryPending && <span className="badge amber">{t('Recovery awaiting review')}</span>}
      <span className={`badge ${status.online ? 'green' : 'red'}`} role="status">
        <i /> {status.online ? t('Online') : t('Offline')}
      </span>
      {status.supervisorApproval && current && <span className="muted">{t('Second approver required')}</span>}
      <span className="pos-spacer" />
      <PrinterButton />
      <button type="button" className="button secondary small" onClick={() => setLocking(true)}>
        <Lock size={14} aria-hidden="true" /> {t('Lock terminal')}
      </button>
      <SignOutButton user={user} onError={setSignOutError} />
      {signOutError && (
        <span className="form-error" role="alert">
          {signOutError}
        </span>
      )}
      {locking && <LockTerminal user={user} onClose={() => setLocking(false)} />}
    </div>
  );
}

/** Lock terminal: signs the user out (the cart and any payment awaiting confirmation stay on this device). */
function LockTerminal({ user, onClose }: { user: Session; onClose: () => void }) {
  const { t } = useLocale();
  const demo = user.tenant.demo === true;
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function lock() {
    if (pending) return;
    setPending(true);
    setError('');
    window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_ENDING));
    try {
      await request('/auth/logout', {});
      endBrowserSession(user);
      window.location.replace(window.location.href);
    } catch (e) {
      window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_RESUMED));
      setError((e as Error).message);
      setPending(false);
    }
  }
  return (
    <Overlay title={t('Lock terminal')} onClose={() => !pending && onClose()}>
      <div className="pos-form">
        <p>
          {demo
            ? t('This signs you out and restarts the demo session.')
            : t('This signs you out. You or the next cashier signs in again to continue.')}{' '}
          {t(
            'The current cart and any payment awaiting confirmation stay saved on this device for your next sign-in. Your register session stays open.',
          )}
        </p>
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
          {t('Cancel')}
        </button>
        <button type="button" className="button primary" disabled={pending} onClick={() => void lock()}>
          {pending ? <LoaderCircle className="spin" size={15} /> : <Lock size={15} />}
          {t('Lock terminal')}
        </button>
      </div>
    </Overlay>
  );
}
