/**
 * V123: registers the app-shell worker (production builds only, see main.tsx) and offers a new build instead of
 * swapping it silently: the page shows "New version available" and reloads only when the user chooses to.
 */

type Listener = () => void;

/** The parts of a registration the update flow uses (a fake in the tests). */
export type ShellRegistration = {
  waiting: { postMessage(message: unknown): void } | null;
  installing: {
    state: string;
    postMessage(message: unknown): void;
    addEventListener(type: 'statechange', listener: Listener): void;
  } | null;
  addEventListener(type: 'updatefound', listener: Listener): void;
  update(): Promise<unknown>;
};

export type ShellContainer = {
  controller: unknown;
  addEventListener(type: 'controllerchange', listener: Listener): void;
};

const UPDATE_CHECK_MS = 60 * 60_000;

let apply: (() => void) | null = null;
const listeners = new Set<Listener>();

/** A new build is installed and waits for the user (null when there is none). */
export const pendingUpdate = () => apply;

export function subscribeUpdate(listener: Listener) {
  listeners.add(listener);
  return () => void listeners.delete(listener);
}

function offer(next: (() => void) | null) {
  apply = next;
  listeners.forEach((listener) => listener());
}

/**
 * Watches one registration: a worker that finished installing while another controls the page is offered as an
 * update (the first install is not: nothing is replaced). Accepting it tells the worker to take over, and the page
 * reloads once the new worker controls it.
 */
export function watchUpdates(registration: ShellRegistration, container: ShellContainer, reload: () => void) {
  let accepted = false;
  const ready = (worker: { postMessage(message: unknown): void } | null) => {
    if (!worker || !container.controller) return;
    offer(() => {
      accepted = true;
      worker.postMessage('skip-waiting');
    });
  };
  ready(registration.waiting);
  registration.addEventListener('updatefound', () => {
    const next = registration.installing;
    next?.addEventListener('statechange', () => {
      if (next.state === 'installed') ready(next);
    });
  });
  container.addEventListener('controllerchange', () => {
    if (!accepted) return;
    accepted = false;
    offer(null);
    reload();
  });
}

export function registerShellWorker() {
  if (typeof navigator === 'undefined' || !('serviceWorker' in navigator)) return;
  const start = () => {
    navigator.serviceWorker
      .register('/sw.js', { scope: '/' })
      .then((registration) => {
        watchUpdates(registration, navigator.serviceWorker, () => window.location.reload());
        window.setInterval(() => void registration.update().catch(() => undefined), UPDATE_CHECK_MS);
      })
      // Without a worker (plain HTTP on a LAN address, private mode) the app still works online.
      .catch(() => undefined);
  };
  if (document.readyState === 'complete') start();
  else window.addEventListener('load', start, { once: true });
}
