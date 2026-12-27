import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { LoaderCircle, LogOut, MailCheck, Monitor } from 'lucide-react';
import type { User } from '../../lib/api';
import { dateTime } from '../admin/api';
import {
  deviceLine,
  listSessions,
  otherWorkspaces,
  revokeOtherSessions,
  revokeSession,
  sendVerification,
} from './account';
import { WorkspaceSwitcher } from './WorkspaceSwitcher';
import type { SignInSession } from './account';
import './account.css';
import { useLocale } from '../i18n/LocaleProvider';
import { formatLocaleDateTime } from '../i18n/locale';
import type { ShopText } from '../i18n/shop/keys';

const METHOD: Record<SignInSession['method'], ShopText> = {
  PASSWORD: 'Password',
  DEMO: 'Demo sign-in',
  INVITATION: 'Accepted an invitation',
  CONTINUED: 'Earlier sign-in',
};

/** One row of the device list (exported for the tests). */
export function SessionRow({
  session,
  busy,
  onRevoke,
}: {
  session: SignInSession;
  busy: boolean;
  onRevoke: (id: string) => void;
}) {
  const { locale, t } = useLocale();
  const when = (value: string) =>
    locale === 'en-LK' ? dateTime(value) : formatLocaleDateTime(locale, value);
  return (
    <li className={session.current ? 'account-session current' : 'account-session'}>
      <Monitor size={16} aria-hidden />
      <div>
        <strong>
          {deviceLine(session)}
          {session.current && <span className="account-session-tag">{t('This browser')}</span>}
        </strong>
        <small>
          {session.workspace} · {METHOD[session.method] ? t(METHOD[session.method]) : session.method} ·{' '}
          {t('signed in {when}', { when: when(session.signedInAt) })} ·{' '}
          {t('last active {when}', { when: when(session.lastActiveAt) })}
          {session.address ? ` · ${session.address}` : ''}
        </small>
      </div>
      {!session.current && (
        <button
          className="button secondary small"
          disabled={busy}
          aria-label={t('Sign out {device}', { device: deviceLine(session) })}
          onClick={() => onRevoke(session.id)}
        >
          {t('Sign out')}
        </button>
      )}
    </li>
  );
}

/**
 * V129 (MB-2b/2c) profile section: confirm the e-mail address, and every browser signed in with this person's sign-in
 * across their workspaces ("Mac · Brave · Colombo, last active …"), each with Sign out, plus Sign out everywhere else.
 */
export function AccountSecurity({ user }: { user: User }) {
  const { t } = useLocale();
  const qc = useQueryClient();
  const sessions = useQuery({ queryKey: ['account-sessions'], queryFn: listSessions });
  const [busy, setBusy] = useState('');
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');

  async function act(name: string, work: () => Promise<string>) {
    setBusy(name);
    setError('');
    setMessage('');
    try {
      setMessage(await work());
      await qc.invalidateQueries({ queryKey: ['account-sessions'] });
    } catch (failure) {
      setError((failure as Error).message);
    } finally {
      setBusy('');
    }
  }

  const list = sessions.data?.sessions ?? [];
  const others = list.filter((session) => !session.current).length;
  return (
    <section className="account-security" aria-label={t('Sign-in security')}>
      {user.emailVerified === false && (
        <div className="account-verify">
          <MailCheck size={16} aria-hidden />
          <span>
            {t('Confirm {email} so password reset links can reach you.', { email: user.email ?? '' })}
          </span>
          <button
            className="button secondary small"
            disabled={!!busy}
            onClick={() =>
              void act('verify', async () => {
                await sendVerification();
                return t('A confirmation link is on its way to {email}.', { email: user.email ?? '' });
              })
            }
          >
            {busy === 'verify' && <LoaderCircle className="spin" size={13} />}
            {t('Send link')}
          </button>
        </div>
      )}
      {otherWorkspaces(user).length > 0 && (
        <>
          <h3>{t('Your workspaces')}</h3>
          <WorkspaceSwitcher user={user} notify={setError} />
        </>
      )}
      <h3>{t('Signed-in devices')}</h3>
      {sessions.isPending ? (
        <p className="muted">{t('Loading…')}</p>
      ) : sessions.isError ? (
        <p className="muted">{t('The device list could not be loaded.')}</p>
      ) : (
        <>
          <p className="muted">
            {t('A sign-in ends after {minutes} minutes without use and after {hours} hours in any case.', {
              minutes: sessions.data.idleMinutes,
              hours: sessions.data.absoluteHours,
            })}
          </p>
          <ul className="account-sessions">
            {list.map((session) => (
              <SessionRow
                key={session.id}
                session={session}
                busy={!!busy}
                onRevoke={(id) =>
                  void act(id, async () => {
                    await revokeSession(id);
                    return t('That browser was signed out.');
                  })
                }
              />
            ))}
          </ul>
          {others > 0 && (
            <button
              className="button secondary small"
              disabled={!!busy}
              onClick={() =>
                void act('others', async () => {
                  const { ended } = await revokeOtherSessions();
                  return ended === 1
                    ? t('1 other browser was signed out.')
                    : t('{count} other browsers were signed out.', { count: ended });
                })
              }
            >
              {busy === 'others' ? <LoaderCircle className="spin" size={13} /> : <LogOut size={13} />}
              {t('Sign out everywhere else')}
            </button>
          )}
        </>
      )}
      {message && (
        <p className="account-note" role="status">
          {message}
        </p>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
    </section>
  );
}
