import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle, TriangleAlert } from 'lucide-react';
import { Overlay } from '../../../components';
import { statementDate } from '../StatementTabs';
import { useAccountingCommand } from '../api';
import { ClosingLines } from './ClosingLines';
import { usePreview, YEAR_END } from './api';
import type { YearDetail } from './api';

export type YearAction = 'prepare' | 'approve' | 'cancel' | 'reopen';

const copy: Record<
  YearAction,
  { title: string; subtitle: string; submit: string; confirm: string; success: string }
> = {
  prepare: {
    title: 'Prepare closing journal',
    subtitle:
      'Moves every income and expense balance of the year into retained earnings. It posts only when a second finance user approves it.',
    submit: 'Prepare closing journal',
    confirm: 'I have reviewed the closing lines below.',
    success: 'Closing journal prepared. It now awaits approval.',
  },
  approve: {
    title: 'Approve and close the year',
    subtitle:
      'Posting the closing journal closes the fiscal year: nothing dated in it can be posted until an administrator reopens it.',
    submit: 'Approve and close year',
    confirm: 'I have reviewed the closing journal and understand that the year will be locked.',
    success: 'Closing journal posted. The fiscal year is closed.',
  },
  cancel: {
    title: 'Cancel closing journal',
    subtitle: 'The prepared closing journal is cancelled and the year returns to open. Nothing is posted.',
    submit: 'Cancel closing journal',
    confirm: 'Cancel this closing journal.',
    success: 'Closing journal cancelled.',
  },
  reopen: {
    title: 'Reopen fiscal year',
    subtitle:
      'The closing journal is reversed on the last day of the year and the year is unlocked. Its months stay closed until reopened in Accounting periods.',
    submit: 'Reopen fiscal year',
    confirm: 'Reverse the closing journal and reopen this year.',
    success: 'Fiscal year reopened. Its closing journal was reversed.',
  },
};

/**
 * One year-end command in a side drawer with an explicit confirmation: prepare (with a note), approve, cancel or
 * reopen (each with a reason). The drawer keeps one idempotency key, so a retry after an error never posts twice.
 */
export function YearActionDrawer({
  action,
  year,
  blocked,
  onClose,
}: {
  action: YearAction;
  year: YearDetail;
  blocked?: string;
  onClose: () => void;
}) {
  const text = copy[action];
  const key = useRef(crypto.randomUUID());
  const { run, busy } = useAccountingCommand();
  const [confirmed, setConfirmed] = useState(false);
  const [error, setError] = useState('');
  const withLines = action === 'prepare' || action === 'approve';
  const preview = usePreview(year.key, withLines);
  const reason = action === 'cancel' || action === 'reopen';

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const body =
      action === 'prepare'
        ? { note: String(form.get('note') ?? '').trim() }
        : reason
          ? { reason: String(form.get('reason') ?? '').trim() }
          : {};
    setError('');
    try {
      await run(`${YEAR_END}/years/${year.key}/${action}`, body, key.current, text.success);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      drawer
      wide
      title={`${text.title} · ${year.label}`}
      subtitle={text.subtitle}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="ye-drawer">
          <dl className="ye-facts">
            <div>
              <dt>Fiscal year</dt>
              <dd>
                {statementDate(year.start)} – {statementDate(year.end)}
              </dd>
            </div>
            <div>
              <dt>Closing date</dt>
              <dd>
                {statementDate(year.end)}
              </dd>
            </div>
            {year.closing && (
              <div>
                <dt>Closing journal</dt>
                <dd>
                  {year.closing.number} · prepared by {year.closing.prepared_by_name}
                </dd>
              </div>
            )}
            {year.closing?.note && (
              <div>
                <dt>Note</dt>
                <dd>{year.closing.note}</dd>
              </div>
            )}
          </dl>
          {withLines && <ClosingLines query={preview} />}
          {action === 'reopen' && (
            <div className="ye-warning" role="note">
              <TriangleAlert size={16} aria-hidden />
              <span>
                Statements of this year become drafts again. Close it again with a new closing journal once the
                correction is posted.
              </span>
            </div>
          )}
          {action === 'prepare' && (
            <label className="field">
              <span>Note (optional)</span>
              <textarea name="note" rows={2} maxLength={400} />
              <em>Up to 400 characters. Shown to the approver.</em>
            </label>
          )}
          {reason && (
            <label className="field">
              <span>Reason</span>
              <textarea name="reason" rows={3} required minLength={5} maxLength={400} />
              <em>At least 5 characters. Kept with the closing journal and in the audit trail.</em>
            </label>
          )}
          <label className="ye-confirm">
            <input type="checkbox" checked={confirmed} onChange={(e) => setConfirmed(e.target.checked)} />
            <span>{text.confirm}</span>
          </label>
          {blocked && (
            <div className="form-error" role="status">
              {blocked}
            </div>
          )}
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Back
          </button>
          <button
            className="button primary"
            disabled={busy || !confirmed || !!blocked || (withLines && !preview.data)}
          >
            {busy && <LoaderCircle className="spin" size={15} />}
            {text.submit}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
