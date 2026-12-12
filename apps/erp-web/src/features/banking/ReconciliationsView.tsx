import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { AnimatePresence } from 'motion/react';
import { LoaderCircle, Plus } from 'lucide-react';
import { Empty, Overlay, Table } from '../../components';
import { date, money, text, today } from '../../lib/format';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { BANKING, REC_STATUS, toneClass, useBankingCommand } from './api';

/** The account's reconciliations, newest first (keyset-paged), and starting a new one. */
export function ReconciliationsView({
  accountId,
  writable,
  onOpen,
}: {
  accountId: string;
  writable: boolean;
  onOpen: (id: string) => void;
}) {
  const paged = useCursorPage(
    [BANKING, 'reconciliations', accountId],
    `/banking/accounts/${encodeURIComponent(accountId)}/reconciliations`,
    {},
    25,
  );
  const [creating, setCreating] = useState(false);
  const inProgress = paged.rows.some((r) => r.status !== 'FINALISED');
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <span className="bank-hint">
            A reconciliation compares the statement balance with the books at a statement end date.
          </span>
        </div>
        <div className="inv-actions">
          <button
            type="button"
            className="button primary small"
            disabled={!writable || inProgress}
            title={inProgress ? 'Finish or delete the reconciliation in progress first' : undefined}
            onClick={() => setCreating(true)}
          >
            <Plus size={14} /> New reconciliation
          </button>
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length === 0 ? (
          <Empty title="No reconciliations yet" body="Start one at the end date of an imported statement." />
        ) : (
          <Table
            compact
            label="Reconciliations"
            rows={paged.rows}
            onRow={(row) => onOpen(row.id)}
            columns={[
              {
                label: 'Reconciliation',
                render: (row) => (
                  <div className="cell-stack">
                    <strong>{text(row.number)}</strong>
                    <span>to {date(row.end_date)}</span>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (row) => (
                  <span className={toneClass(REC_STATUS[text(row.status)]?.tone ?? 'gray')}>
                    <i />
                    {REC_STATUS[text(row.status)]?.label ?? text(row.status)}
                    {Number(row.version) > 1 ? ` · v${text(row.version)}` : ''}
                  </span>
                ),
              },
              {
                label: 'Statement',
                render: (row) => (
                  <span className="acc-amount">
                    {row.statement_balance == null ? '—' : money(row.statement_balance)}
                  </span>
                ),
              },
              {
                label: 'Books',
                render: (row) => (
                  <span className="acc-amount">
                    {row.book_balance == null ? '—' : money(row.book_balance)}
                  </span>
                ),
              },
              {
                label: 'Finalised',
                render: (row) =>
                  row.finalised_at
                    ? `${date(row.finalised_at)} · ${text(row.approved_by_name || row.finalised_by_name)}`
                    : '—',
              },
            ]}
          />
        )}
        <PageFooter paged={paged} label="reconciliations" />
      </PageState>
      <AnimatePresence>
        {creating && (
          <NewReconciliation accountId={accountId} onClose={() => setCreating(false)} onCreated={onOpen} />
        )}
      </AnimatePresence>
    </>
  );
}

function NewReconciliation({
  accountId,
  onClose,
  onCreated,
}: {
  accountId: string;
  onClose: () => void;
  onCreated: (id: string) => void;
}) {
  const { run, busy } = useBankingCommand();
  const key = useRef(crypto.randomUUID());
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    setError('');
    try {
      const created = await run<{ id: string }>(
        `/banking/accounts/${encodeURIComponent(accountId)}/reconciliations`,
        { endDate: v.endDate, statementBalance: v.statementBalance === '' ? null : v.statementBalance },
        key.current,
        'Reconciliation started.',
      );
      onClose();
      onCreated(created.id);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title="New reconciliation"
      subtitle="Use the closing date and balance printed on the bank statement."
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Statement end date</span>
            <input name="endDate" type="date" required max={today()} defaultValue={today()} />
          </label>
          <label className="field">
            <span>
              Statement closing balance<small>Optional</small>
            </span>
            <input name="statementBalance" type="number" step="0.01" />
            <em>Blank: the running balance or the imported lines give it.</em>
          </label>
          {error && (
            <div className="form-error" role="alert" style={{ gridColumn: '1 / -1' }}>
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Start
          </button>
        </div>
      </form>
    </Overlay>
  );
}
