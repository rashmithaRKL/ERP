import type { RequestError } from '../../lib/api';

/**
 * MB-0i step-up for the operator console. Every unsafe `/api/operator/**` request answers 401 problem+json
 * `{code: "STEP_UP_REQUIRED", stepUpValidMinutes, …}` when the operator has not confirmed their password and code
 * within the last `stepUpValidMinutes` (API.md, V114 contract). This 401 is not a sign-out. `withStepUp` asks once
 * (through the prompt the console registers), then repeats the original request exactly once with the same
 * idempotency key. Requests that fail at the same time share one prompt. Nothing here stores the password or the code.
 */

/** What the refusal says: how long a step-up stays valid. */
export type StepUpRequest = { validMinutes: number };

/** Resolves `true` after a successful step-up, `false` when the operator cancelled. */
export type StepUpPrompt = (request: StepUpRequest) => Promise<boolean>;

export const STEP_UP_REQUIRED = 'STEP_UP_REQUIRED';
export const STEP_UP_CANCELLED = 'STEP_UP_CANCELLED';
/** The V114 window, used when the refusal does not carry `stepUpValidMinutes`. */
export const DEFAULT_STEP_UP_MINUTES = 5;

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

/** `stepUpValidMinutes` of a `STEP_UP_REQUIRED` refusal. */
export function stepUpRequest(error: unknown): StepUpRequest {
  const minutes = (error as RequestError | undefined)?.problem?.stepUpValidMinutes;
  return {
    validMinutes:
      typeof minutes === 'number' && Number.isFinite(minutes) && minutes > 0
        ? minutes
        : DEFAULT_STEP_UP_MINUTES,
  };
}

function askOnce(request: StepUpRequest) {
  pending ??= prompt!(request).finally(() => {
    pending = undefined;
  });
  return pending;
}

export async function withStepUp<T>(run: () => Promise<T>): Promise<T> {
  try {
    return await run();
  } catch (error) {
    if (!isStepUpRequired(error) || !prompt) throw error;
    if (!(await askOnce(stepUpRequest(error)))) {
      const cancelled: RequestError = new Error(
        'The change was not made. Confirm your password and code to continue.',
      );
      cancelled.code = STEP_UP_CANCELLED;
      throw cancelled;
    }
    return run();
  }
}
