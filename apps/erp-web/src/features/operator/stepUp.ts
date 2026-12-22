import type { RequestError } from '../../lib/api';

/**
 * MB-0i step-up for the operator console. A sensitive operator command answers HTTP 401 `STEP_UP_REQUIRED` when the
 * operator has not confirmed their password and two-step code recently. `withStepUp` asks once (through the prompt the
 * console registers), then repeats the original request exactly once with the same idempotency key. Requests that
 * fail at the same time share one prompt. Nothing here stores the password or the code.
 */

/** Resolves `true` after a successful step-up, `false` when the operator cancelled. */
export type StepUpPrompt = () => Promise<boolean>;

export const STEP_UP_REQUIRED = 'STEP_UP_REQUIRED';
export const STEP_UP_CANCELLED = 'STEP_UP_CANCELLED';

let prompt: StepUpPrompt | undefined;
let pending: Promise<boolean> | undefined;

/** Registers the console's step-up dialog; returns the function that removes it. */
export function setStepUpPrompt(next: StepUpPrompt) {
  prompt = next;
  return () => {
    if (prompt === next) prompt = undefined;
  };
}

export function isStepUpRequired(error: unknown) {
  const e = error as RequestError | undefined;
  return e?.status === 401 && e.code === STEP_UP_REQUIRED;
}

function askOnce() {
  pending ??= prompt!().finally(() => {
    pending = undefined;
  });
  return pending;
}

export async function withStepUp<T>(run: () => Promise<T>): Promise<T> {
  try {
    return await run();
  } catch (error) {
    if (!isStepUpRequired(error) || !prompt) throw error;
    if (!(await askOnce())) {
      const cancelled: RequestError = new Error(
        'The change was not made. Confirm your password and code to continue.',
      );
      cancelled.code = STEP_UP_CANCELLED;
      throw cancelled;
    }
    return run();
  }
}
