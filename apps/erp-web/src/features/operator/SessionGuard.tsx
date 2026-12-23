import { useEffect, useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Clock } from 'lucide-react';
import { Overlay } from '../../components';
import type { OperatorUser } from '../../lib/api';
import { dateTime } from '../inventory/shared';
import { operatorApi } from './api';
import { DEFAULT_IDLE_SECONDS, idleState, lastOperatorContact, onOperatorContact } from './session';

/**
 * "Last sign-in 21 Dec 2026, 10:42 from 203.0.113.5" (`previousSignIn`, the completed sign-in before this one, MB-0i),
 * so the operator notices a sign-in that was not theirs; this sign-in's address (`lastLoginAddress`) as its title.
 */
export function LastSignIn({ user }: { user: OperatorUser }) {
  if (user.previousSignIn === undefined) return null;
  const previous = user.previousSignIn;
  return (
    <span
      className="op-last-sign-in"
      title={user.lastLoginAddress ? `This sign-in from ${user.lastLoginAddress}` : undefined}
    >
      {previous
        ? `Last sign-in ${dateTime(previous.at)}${previous.address ? ` from ${previous.address}` : ''}`
        : 'No earlier sign-in recorded'}
    </span>
  );
}

/**
 * Warns one minute before the operator session ends and signs out when it does, from `GET /auth/me` `session`
 * (`idleTimeoutMinutes`, `expiresAt`). Any answered operator request renews the idle period, so nothing is polled.
 * "Stay signed in" calls the keep-alive route, which renews only the idle period: `expiresAt` cannot be extended.
 */
export function IdleGuard({ user, onExpired }: { user: OperatorUser; onExpired: () => void }) {
  const [session, setSession] = useState(user.session);
  const idleSeconds = session?.idleTimeoutMinutes ? session.idleTimeoutMinutes * 60 : DEFAULT_IDLE_SECONDS;
  const parsed = session?.expiresAt ? Date.parse(session.expiresAt) : NaN;
  const absolute = Number.isNaN(parsed) ? null : parsed;
  const [contact, setContact] = useState(lastOperatorContact);
  const [now, setNow] = useState(() => Date.now());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => onOperatorContact(() => setContact(lastOperatorContact())), []);
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, []);
  const state = idleState(now, contact, idleSeconds, absolute);
  const expired = useRef(false);
  useEffect(() => {
    if (state.phase !== 'expired' || expired.current) return;
    expired.current = true;
    onExpired();
  }, [state.phase, onExpired]);
  async function stay() {
    setPending(true);
    setError('');
    try {
      setSession(await operatorApi.keepAlive());
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }
  const minutes = Math.floor(state.secondsLeft / 60);
  const seconds = String(state.secondsLeft % 60).padStart(2, '0');
  return (
    <AnimatePresence>
      {state.phase === 'warning' && (
        <Overlay
          key="idle"
          title={state.absolute ? 'Your session is ending' : 'Are you still there?'}
          subtitle="For security, the console signs out inactive sessions."
          onClose={() => void (state.absolute ? undefined : stay())}
          focusFirstField={false}
        >
          <div className="drawer-body platform-stack">
            <p className="op-idle-count" role="timer" aria-live="off">
              <Clock size={18} aria-hidden="true" /> Signing out in {minutes}:{seconds}
            </p>
            <p role="status">
              {state.absolute
                ? 'This session has reached its maximum length. Sign in again to keep working.'
                : 'Choose Stay signed in to keep working, or sign out now.'}
            </p>
            {error && (
              <div className="form-error" role="alert">
                {error}
              </div>
            )}
          </div>
          <div className="dialog-footer">
            <button type="button" className="button secondary" onClick={onExpired}>
              Sign out now
            </button>
            {!state.absolute && (
              <button
                type="button"
                className="button primary"
                autoFocus
                disabled={pending}
                onClick={() => void stay()}
              >
                Stay signed in
              </button>
            )}
          </div>
        </Overlay>
      )}
    </AnimatePresence>
  );
}
