import { createContext, useContext, useLayoutEffect, useMemo, useRef, useSyncExternalStore } from 'react';
import type { ReactNode } from 'react';
import { SESSION_CHANGED } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { OfflineQueueEngine } from './engine';
import type { QueueSnapshot, QueueSubmission, QueueSubmitResult } from './engine';
import { queueStore } from './store';
import type { QueueJob, QueueOwner } from './store';
import { isQueueablePath, sendQueuedWrite, verifyQueueSession } from './transport';

export const OFFLINE_QUEUE_SESSION_ENDING = 'dex:offline-queue-session-ending';
export const OFFLINE_QUEUE_SESSION_RESUMED = 'dex:offline-queue-session-resumed';

type OfflineQueue = QueueSnapshot & {
  submit(input: QueueSubmission): Promise<QueueSubmitResult>;
  retry(id: number): Promise<void>;
  discard(id: number): Promise<void>;
};

const QueueContext = createContext<OfflineQueue | null>(null);

export function OfflineQueueProvider({
  owner: { tenantId, userId },
  onDelivered,
  children,
}: {
  owner: QueueOwner;
  onDelivered?(job: QueueJob): void | Promise<void>;
  children: ReactNode;
}) {
  const engine = useMemo(
    () =>
      new OfflineQueueEngine(
        { tenantId, userId },
        {
          store: queueStore,
          isQueueablePath,
          verifyQueueSession,
          sendQueuedWrite,
          isOnline: () => typeof navigator === 'undefined' || navigator.onLine !== false,
          now: Date.now,
          makeKey: newRequestKey,
        },
      ),
    [tenantId, userId],
  );
  const snapshot = useSyncExternalStore(engine.subscribe, engine.getSnapshot, engine.getSnapshot);
  const delivery = useRef(onDelivered);

  useLayoutEffect(() => {
    delivery.current = onDelivered;
  }, [onDelivered]);

  useLayoutEffect(() => {
    let channel: BroadcastChannel | undefined;
    try {
      channel = new BroadcastChannel('dexlanka-offline-queue');
    } catch {
      // The periodic check also works when the browser has no broadcast support.
    }
    const check = () => void engine.sync();
    const wake = () => void engine.sync(true);
    const start = () => {
      engine.start({
        onChanged: () => channel?.postMessage('queue-changed'),
        onDelivered: (job) => delivery.current?.(job),
      });
      check();
    };
    if (channel) channel.onmessage = check;
    start();
    const interval = window.setInterval(check, 5_000);
    window.addEventListener('online', wake);
    window.addEventListener('offline', check);
    window.addEventListener('focus', wake);
    window.addEventListener(OFFLINE_QUEUE_SESSION_ENDING, engine.stop);
    window.addEventListener(OFFLINE_QUEUE_SESSION_RESUMED, start);
    window.addEventListener(SESSION_CHANGED, engine.stop);
    return () => {
      engine.stop();
      window.clearInterval(interval);
      channel?.close();
      window.removeEventListener('online', wake);
      window.removeEventListener('offline', check);
      window.removeEventListener('focus', wake);
      window.removeEventListener(OFFLINE_QUEUE_SESSION_ENDING, engine.stop);
      window.removeEventListener(OFFLINE_QUEUE_SESSION_RESUMED, start);
      window.removeEventListener(SESSION_CHANGED, engine.stop);
    };
  }, [engine]);

  const value = useMemo(
    () => ({ ...snapshot, submit: engine.submit, retry: engine.retry, discard: engine.discard }),
    [engine, snapshot],
  );
  return <QueueContext.Provider value={value}>{children}</QueueContext.Provider>;
}

export function useOfflineQueue() {
  const queue = useContext(QueueContext);
  if (!queue) throw new Error('The offline queue requires an authenticated workspace.');
  return queue;
}
