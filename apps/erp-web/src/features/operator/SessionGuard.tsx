import { useEffect, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Clock } from 'lucide-react';
import { Overlay } from '../../components';
import { dateTime } from '../inventory/shared';
import { operatorApi, operatorKey } from './api';
import type { OperatorSessionInfo } from './api';
import { DEFAULT_IDLE_SECONDS, idleState, lastOperatorContact, onOperatorContact } from './session';

export function useOperatorSession() {
  return useQuery({
    queryKey: [...operatorKey, 'session'],
    queryFn: operatorApi.session,
    staleTime: Infinity,
    retry: false,
  });
}

/** "Last sign-in 21 Dec 2026, 10:42 from 203.0.113.5" (the sign-in before this one). */
export function LastSignIn({ info }: { info?: OperatorSessionInfo }) {
  const previous = info?.previousSignIn;
  if (!info) return null;
  return (
    <span className="op-last-sign-in">
      {previous
        ? `Last sign-in ${dateTime(previous.at)}${previous.ip ? ` from ${previous.ip}` : ''}`
        : 'First sign-in on this account'}
    </span>
  );
}

/**
 * Warns one minute before the operator session ends and signs out when it does. "Stay signed in" asks the server
 * (which renews the idle period); the absolute session end cannot be extended.
 */
export function IdleGuard({ info, onExpired }: { info?: OperatorSessionInfo; onExpired: () => void }) {
  const idleSeconds = info?.idleTimeoutSeconds ?? DEFAULT_IDLE_SECONDS;
  const absolute = info?.absoluteExpiresAt ? Date.parse(info.absoluteExpiresAt) : null;
  const [contact, setContact] = useState(lastOperatorContact);
  const [now, setNow] = useState(() => Date.now());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => onOperatorContact(() => setContact(lastOperatorContact())), []);
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, []);
  const state = idleState(now, contact, idleSeconds, Number.isNaN(absolute) ? null : absolute);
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
      await operatorApi.session();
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
