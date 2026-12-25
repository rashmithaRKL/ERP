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

const METHOD: Record<SignInSession['method'], string> = {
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
  return (
    <li className={session.current ? 'account-session current' : 'account-session'}>
      <Monitor size={16} aria-hidden />
      <div>
        <strong>
          {deviceLine(session)}
          {session.current && <span className="account-session-tag">This browser</span>}
        </strong>
        <small>
          {session.workspace} · {METHOD[session.method] ?? session.method} · signed in{' '}
          {dateTime(session.signedInAt)}
          {' · '}last active {dateTime(session.lastActiveAt)}
          {session.address ? ` · ${session.address}` : ''}
        </small>
      </div>
      {!session.current && (
        <button
          className="button secondary small"
          disabled={busy}
          aria-label={`Sign out ${deviceLine(session)}`}
          onClick={() => onRevoke(session.id)}
        >
          Sign out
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
    <section className="account-security" aria-label="Sign-in security">
      {user.emailVerified === false && (
        <div className="account-verify">
          <MailCheck size={16} aria-hidden />
          <span>Confirm {user.email} so password reset links can reach you.</span>
          <button
            className="button secondary small"
            disabled={!!busy}
            onClick={() =>
              void act('verify', async () => {
                await sendVerification();
                return `A confirmation link is on its way to ${user.email}.`;
              })
            }
          >
            {busy === 'verify' && <LoaderCircle className="spin" size={13} />}
            Send link
          </button>
        </div>
      )}
      {otherWorkspaces(user).length > 0 && (
        <>
          <h3>Your workspaces</h3>
          <WorkspaceSwitcher user={user} notify={setError} />
        </>
      )}
      <h3>Signed-in devices</h3>
      {sessions.isPending ? (
        <p className="muted">Loading…</p>
      ) : sessions.isError ? (
        <p className="muted">The device list could not be loaded.</p>
      ) : (
        <>
          <p className="muted">
            A sign-in ends after {sessions.data.idleMinutes} minutes without use and after{' '}
            {sessions.data.absoluteHours} hours in any case.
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
                    return 'That browser was signed out.';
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
                  return `${ended} other ${ended === 1 ? 'browser was' : 'browsers were'} signed out.`;
                })
              }
            >
              {busy === 'others' ? <LoaderCircle className="spin" size={13} /> : <LogOut size={13} />}
              Sign out everywhere else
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
