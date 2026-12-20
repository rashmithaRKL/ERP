import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { batchScope, isBatch, requestDetails } from './api';

export function BackdatingRequestDialog({
  problem,
  onClose,
}: {
  problem: Record<string, unknown>;
  onClose: () => void;
}) {
  const { notify, refresh } = useWorkspace();
  const queries = useQueryClient();
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [sent, setSent] = useState(false);
  const key = useRef(crypto.randomUUID());
  const details = requestDetails(problem);
  const waiting = !!problem.pendingRequestId || sent;
  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!details || busy || reason.trim().length < 5) return;
    setBusy(true);
    setError('');
    try {
      await request('/backdating/requests', { ...details, reason: reason.trim() }, key.current);
      setSent(true);
      notify('Backdating approval requested successfully.');
      await Promise.all([queries.invalidateQueries({ queryKey: ['backdating'] }), refresh()]);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Overlay
      title="Backdating approval required"
      onClose={() => {
        if (!busy) onClose();
      }}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <p>
            {typeof problem.detail === 'string'
              ? problem.detail
              : 'This posting is before the permitted backdating window.'}
          </p>
          {typeof problem.subjectLabel === 'string' && <p>{problem.subjectLabel}</p>}
          {details && isBatch(details.documentType) && <p>{batchScope}</p>}
          {waiting ? (
            <p role="status">
              Your request is waiting for approval. After another finance user or administrator approves it,
              return to the document and post again. No posting has been saved.
            </p>
          ) : details ? (
            <label className="field">
              <span>Reason (5–400 characters)</span>
              <textarea
                required
                minLength={5}
                maxLength={400}
                rows={3}
                value={reason}
                onChange={(e) => setReason(e.target.value)}
              />
            </label>
          ) : (
            <p role="alert">Request details are unavailable. Open Accounting periods to request approval.</p>
          )}
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Close
          </button>
          {!waiting && details && (
            <button className="button primary" disabled={busy || reason.trim().length < 5}>
              Request approval
            </button>
          )}
        </div>
      </form>
    </Overlay>
  );
}
