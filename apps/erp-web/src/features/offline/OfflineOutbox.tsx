import { useId, useLayoutEffect, useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { CircleAlert, CloudOff, CloudUpload } from 'lucide-react';
import { Overlay } from '../../components';
import { useOfflineQueue } from './OfflineQueueProvider';

const STATUS = {
  ready: 'Waiting to send.',
  syncing: 'Sending queued writes.',
  offline: 'Waiting for a connection to the server.',
  'sign-in': 'Sign in again with this account to resume sending.',
  blocked: 'Review the blocked write before later writes can be sent.',
  'storage-unavailable':
    'The browser could not open its queue storage. Connect to the server to submit writes.',
};

const FAILURE_MESSAGES = new Map([
  ['conflict', 'The server reported a conflict. Check the current record before retrying.'],
  ['permission', 'The server refused permission. Check your access before retrying.'],
  [
    'validation',
    'The server rejected the submitted values. Review the entry before retrying or discarding it.',
  ],
  ['rejected', 'The server rejected this write.'],
  ['unsupported', 'This write is no longer supported in the queue.'],
]);

const savedAt = new Intl.DateTimeFormat('en-LK', { dateStyle: 'medium', timeStyle: 'short' });

export function OfflineOutbox() {
  const { mode, entries, retry, discard } = useOfflineQueue();
  const [open, setOpen] = useState(false);
  const [confirmation, setConfirmation] = useState<number>();
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<{ message: string; failed?: boolean }>();
  const summaryRef = useRef<HTMLParagraphElement>(null);
  const cancelRef = useRef<HTMLButtonElement>(null);
  const discardRef = useRef<HTMLButtonElement>(null);
  const statusId = useId();
  const warningId = useId();

  const pending = entries.filter((entry) => entry.state === 'pending');
  const review = entries.filter((entry) => entry.state === 'blocked');
  const hasIssue = mode !== 'ready' && mode !== 'syncing';
  const showOpener = entries.length > 0 || hasIssue;
  const summary = showOpener ? STATUS[mode] : 'The write queue is empty.';
  const countMessage = `${entries.length} ${entries.length === 1 ? 'write' : 'writes'} in the queue.`;
  const Icon = mode === 'offline' ? CloudOff : hasIssue ? CircleAlert : CloudUpload;

  useLayoutEffect(() => {
    if (confirmation !== undefined) cancelRef.current?.focus();
  }, [confirmation]);

  async function act(action: 'retry' | 'discard', id: number) {
    if (busy) return;
    summaryRef.current?.focus();
    setBusy(true);
    setFeedback({ message: action === 'retry' ? 'Requesting a retry…' : 'Discarding from this browser…' });
    try {
      if (action === 'retry') {
        await retry(id);
        setFeedback({ message: 'Retry requested.' });
      } else {
        await discard(id);
        setConfirmation(undefined);
        setFeedback({ message: 'Discarded from this browser.' });
      }
    } catch {
      setFeedback({
        failed: true,
        message:
          action === 'retry'
            ? 'Could not retry this write. Check the queue and try again.'
            : 'Could not discard this write. Wait for any active send to finish and check the queue again.',
      });
    } finally {
      setBusy(false);
    }
  }

  function close() {
    setOpen(false);
    setConfirmation(undefined);
  }

  return (
    <>
      <span id={statusId} className="sr-only" role="status">
        {showOpener ? `${countMessage} ${summary}` : summary}
      </span>
      {showOpener && (
        <button
          type="button"
          className={`offline-outbox-trigger ${hasIssue ? 'offline-outbox-trigger-attention' : ''}`}
          aria-label="Open write queue"
          aria-describedby={statusId}
          aria-haspopup="dialog"
          onClick={() => {
            setFeedback(undefined);
            setOpen(true);
          }}
        >
          <Icon size={16} aria-hidden="true" />
          <span className="offline-outbox-trigger-label">Write queue</span>
          {entries.length > 0 && <span className="offline-outbox-count">{entries.length}</span>}
        </button>
      )}
      <AnimatePresence>
        {open && (
          <Overlay
            title="Write queue"
            subtitle="Queued writes are saved in this browser for your account."
            onClose={close}
          >
            <div className="offline-outbox-body">
              <p ref={summaryRef} tabIndex={-1} className="offline-outbox-summary" role="status">
                {summary}
              </p>
              <p
                role="status"
                className={
                  feedback ? `offline-outbox-feedback ${feedback.failed ? 'failed' : ''}` : 'sr-only'
                }
              >
                {feedback?.message}
              </p>
              {[
                { title: 'Needs review', items: review },
                { title: 'Pending', items: pending },
              ].map(({ title, items }) =>
                items.length ? (
                  <section key={title}>
                    <h3>{title}</h3>
                    {title === 'Pending' && (
                      <p className="offline-outbox-detail">These writes need a connection to the server.</p>
                    )}
                    <ul className="offline-outbox-list" role="list">
                      {items.map(({ id, label, createdAt, state, failure }) => {
                        const saved = new Date(createdAt);
                        const confirming = confirmation === id;
                        return (
                          <li className="offline-outbox-entry" key={id}>
                            <div className="offline-outbox-entry-heading">
                              <div>
                                <strong>{label}</strong>
                                {Number.isFinite(saved.getTime()) && (
                                  <p className="offline-outbox-detail">
                                    Saved <time dateTime={saved.toISOString()}>{savedAt.format(saved)}</time>
                                  </p>
                                )}
                              </div>
                              <div className="offline-outbox-actions">
                                {state === 'blocked' && failure !== 'unsupported' && (
                                  <button
                                    type="button"
                                    className="button secondary small"
                                    disabled={busy}
                                    aria-label={`Retry ${label}`}
                                    onClick={() => {
                                      setConfirmation(undefined);
                                      void act('retry', id);
                                    }}
                                  >
                                    Retry
                                  </button>
                                )}
                                <button
                                  type="button"
                                  className="button secondary small"
                                  disabled={busy}
                                  aria-label={`Discard ${label}`}
                                  aria-expanded={confirming}
                                  onClick={(event) => {
                                    discardRef.current = event.currentTarget;
                                    setFeedback(undefined);
                                    setConfirmation(confirming ? undefined : id);
                                  }}
                                >
                                  Discard
                                </button>
                              </div>
                            </div>
                            {state === 'blocked' && (
                              <p className="offline-outbox-reason">
                                {FAILURE_MESSAGES.get(failure ?? '') ??
                                  'This write needs review before it can be sent.'}
                              </p>
                            )}
                            {confirming && (
                              <div
                                className="offline-outbox-confirm"
                                role="group"
                                aria-label={`Confirm discard of ${label}`}
                              >
                                <p id={warningId}>
                                  Discarding removes the write from this browser’s queue. A previous attempt
                                  may have reached the server. Check the record before submitting it again.
                                </p>
                                <div className="offline-outbox-actions">
                                  <button
                                    ref={cancelRef}
                                    type="button"
                                    className="button secondary small"
                                    disabled={busy}
                                    onClick={() => {
                                      setConfirmation(undefined);
                                      discardRef.current?.focus();
                                    }}
                                  >
                                    Cancel
                                  </button>
                                  <button
                                    type="button"
                                    className="button primary small"
                                    aria-describedby={warningId}
                                    disabled={busy}
                                    onClick={() => void act('discard', id)}
                                  >
                                    Discard from this browser
                                  </button>
                                </div>
                              </div>
                            )}
                          </li>
                        );
                      })}
                    </ul>
                  </section>
                ) : null,
              )}
            </div>
          </Overlay>
        )}
      </AnimatePresence>
    </>
  );
}
