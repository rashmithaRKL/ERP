import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { AnimatePresence } from 'motion/react';
import { LoaderCircle, ShieldCheck } from 'lucide-react';
import { Overlay } from '../../components';
import { operatorApi } from './api';
import { DEFAULT_STEP_UP_MINUTES, setStepUpPrompt } from './stepUp';

/**
 * Renders the step-up dialog whenever an operator request answers 401 STEP_UP_REQUIRED (see `stepUp.ts`). The
 * password and code live only in the form's inputs and are gone when the dialog closes.
 */
export function StepUpHost() {
  const [validMinutes, setValidMinutes] = useState<number>();
  const resolver = useRef<((ok: boolean) => void) | undefined>(undefined);
  useEffect(
    () =>
      setStepUpPrompt(
        (request) =>
          new Promise<boolean>((resolve) => {
            resolver.current = resolve;
            setValidMinutes(request.validMinutes);
          }),
      ),
    [],
  );
  function finish(ok: boolean) {
    resolver.current?.(ok);
    resolver.current = undefined;
    setValidMinutes(undefined);
  }
  return (
    <AnimatePresence>
      {validMinutes !== undefined && (
        <StepUpDialog key="step-up" validMinutes={validMinutes} onDone={finish} />
      )}
    </AnimatePresence>
  );
}

function StepUpDialog({
  validMinutes = DEFAULT_STEP_UP_MINUTES,
  onDone,
}: {
  validMinutes?: number;
  onDone: (ok: boolean) => void;
}) {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const values = new FormData(form);
    setPending(true);
    setError('');
    try {
      await operatorApi.stepUp(String(values.get('password') ?? ''), String(values.get('code') ?? '').trim());
      onDone(true);
    } catch (e) {
      form.reset();
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <Overlay
      title="Confirm it’s you"
      subtitle={`This change needs your password and a fresh code from your authenticator app. The confirmation covers your changes for the next ${validMinutes} minutes.`}
      onClose={() => !pending && onDone(false)}
      className="op-step-up"
    >
      <form onSubmit={(event) => void submit(event)} autoComplete="off">
        <div className="form-fields">
          <label className="field">
            <span>Password</span>
            <input
              name="password"
              type="password"
              required
              maxLength={1024}
              autoComplete="current-password"
            />
          </label>
          <label className="field">
            <span>Code from your authenticator app</span>
            <input
              name="code"
              required
              maxLength={16}
              autoComplete="one-time-code"
              autoCapitalize="none"
              spellCheck={false}
              placeholder="123456"
            />
            <em>Or an unused recovery code; it is then used up.</em>
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={pending} onClick={() => onDone(false)}>
            Cancel
          </button>
          <button className="button primary" disabled={pending}>
            {pending ? (
              <LoaderCircle size={16} className="spin" />
            ) : (
              <ShieldCheck size={16} aria-hidden="true" />
            )}
            Confirm and continue
          </button>
        </div>
      </form>
    </Overlay>
  );
}
