import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { ArrowDownToLine, Check, LoaderCircle, Printer, RotateCcw, Trash2, Undo2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { date, money, num, text, today } from '../../lib/format';
import { download } from '../admin/api';
import { printStatement } from '../accounting/StatementTabs';
import { QueryState } from '../inventory/shared';
import { ReasonDialog } from './ReasonDialog';
import { BANKING, REC_STATUS, bankLabel, toneClass, useBankingCommand } from './api';
import type { ReconciliationDetail } from './api';

const itemDate = (row: Row) => row.item_date ?? row.posting_date ?? row.txn_date;
const itemDocument = (row: Row) => text(row.document ?? row.reference);

/**
 * A reconciliation (V50): the figures (statement balance plus outstanding deposits less unpresented payments against
 * the book balance plus unrecorded statement items; the difference must be zero), the items (live while open, frozen
 * once finalised), the adjustment journals of the period, and the actions the viewer may take (edit, finalise,
 * approve/return, delete, ADMIN reopen), print and an audited CSV.
 */
export function ReconciliationDrawer({
  id,
  writable,
  onClose,
}: {
  id: string;
  writable: boolean;
  onClose: () => void;
}) {
  const query = useQuery({
    queryKey: [BANKING, 'reconciliation', id],
    queryFn: () => request<ReconciliationDetail>(`/banking/reconciliations/${encodeURIComponent(id)}`),
  });
  const { notify } = useWorkspace();
  const { run, busy } = useBankingCommand();
  const keys = useRef<Record<string, string>>({});
  const keyFor = (action: string) => (keys.current[action] ??= crypto.randomUUID());
  const [dialog, setDialog] = useState<'return' | 'reopen'>();
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState('');
  const d = query.data;
  const rec = d?.reconciliation;
  const path = `/banking/reconciliations/${encodeURIComponent(id)}`;

  async function act(action: 'finalise' | 'approve' | 'delete', success: string) {
    setError('');
    try {
      const result = await run<Row>(
        `${path}/${action}`,
        {},
        keyFor(`${action}:${text(rec?.version)}`),
        success,
      );
      if (action === 'delete') onClose();
      else if (action === 'finalise' && result.status === 'PENDING_APPROVAL')
        notify(
          'You recorded adjustment journals in this period: a second person approves the reconciliation.',
        );
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    setError('');
    try {
      await run(
        path,
        { endDate: v.endDate, statementBalance: v.statementBalance === '' ? null : v.statementBalance },
        crypto.randomUUID(),
        'Reconciliation saved.',
      );
      setEditing(false);
    } catch (err) {
      setError((err as Error).message);
    }
  }

  async function exportCsv() {
    try {
      await download(`${path}/export`, 'bank-reconciliation.csv');
      notify('Reconciliation report downloaded.');
    } catch (e) {
      notify((e as Error).message);
    }
  }

  function print() {
    if (!d || !rec) return;
    const f = d.figures;
    const rows: string[][] = [
      ['Balance per bank statement', '', '', money(f.statementBalance)],
      ['Add: outstanding deposits', '', '', money(f.outstandingDeposits)],
      ...d.deposits.map((r) => [
        '',
        date(itemDate(r)),
        `${itemDocument(r)} ${text(r.description)}`,
        money(r.amount),
      ]),
      ['Less: unpresented payments', '', '', money(f.unpresentedPayments)],
      ...d.payments.map((r) => [
        '',
        date(itemDate(r)),
        `${itemDocument(r)} ${text(r.description)}`,
        money(r.amount),
      ]),
      ['Adjusted bank balance', '', '', money(f.adjustedBank)],
      ['Balance per books', '', '', money(f.bookBalance)],
      ['Add: unrecorded statement items', '', '', money(f.unrecordedItems)],
      ...d.unrecorded.map((r) => [
        '',
        date(itemDate(r)),
        `${text(r.reference ?? r.document)} ${text(r.description)}`,
        money(r.amount),
      ]),
      ['Adjusted book balance', '', '', money(f.adjustedBook)],
      ['Difference', '', '', money(f.difference)],
    ];
    printStatement(
      `Bank reconciliation ${text(rec.number)}`,
      `${d.company} · ${bankLabel(d.account)} (${text(d.account.accountCode)}) · statement to ${date(rec.end_date)} · ${
        REC_STATUS[text(rec.status)]?.label ?? text(rec.status)
      }`,
      ['', 'Date', 'Item', 'Amount'],
      rows,
    );
  }

  const status = text(rec?.status);
  const zero = d ? Math.round(num(d.figures.difference) * 100) === 0 : false;
  return (
    <Overlay
      drawer
      title={rec ? `Bank reconciliation ${text(rec.number)}` : 'Bank reconciliation'}
      subtitle={d ? `${bankLabel(d.account)} · statement to ${date(rec?.end_date)}` : undefined}
      onClose={onClose}
    >
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {d && rec && (
          <div className="bank-rec">
            <div className="bank-rec-status">
              <span className={toneClass(REC_STATUS[status]?.tone ?? 'gray')}>
                <i />
                {REC_STATUS[status]?.label ?? status}
              </span>
              {d.frozen && (
                <span className="bank-hint">Frozen at finalisation · {num(d.locked)} matches locked</span>
              )}
              {status === 'PENDING_APPROVAL' && (
                <span className="bank-hint">{text(rec.approval_reason)}</span>
              )}
              {rec.return_reason && status === 'OPEN' && (
                <span className="bank-hint">Returned: {text(rec.return_reason)}</span>
              )}
              {rec.reopen_reason && <span className="bank-hint">Reopened: {text(rec.reopen_reason)}</span>}
            </div>
            <table className="bank-figures">
              <tbody>
                <Figure label="Balance per bank statement" value={d.figures.statementBalance} />
                <Figure label="Add: outstanding deposits" value={d.figures.outstandingDeposits} />
                <Figure label="Less: unpresented payments" value={d.figures.unpresentedPayments} />
                <Figure label="Adjusted bank balance" value={d.figures.adjustedBank} strong />
                <Figure label="Balance per books" value={d.figures.bookBalance} />
                <Figure label="Add: unrecorded statement items" value={d.figures.unrecordedItems} />
                <Figure label="Adjusted book balance" value={d.figures.adjustedBook} strong />
                <Figure label="Difference" value={d.figures.difference} strong attention={!zero} />
              </tbody>
            </table>
            {!d.frozen && !zero && (
              <p className="bank-note" role="note">
                {num(d.figures.openingDifference)
                  ? `The opening balance differs from the books at the opening date by ${money(d.figures.openingDifference)}. `
                  : ''}
                {num(d.figures.statementGap)
                  ? `The statement balance differs from the imported lines by ${money(d.figures.statementGap)}: lines may be missing.`
                  : ''}
              </p>
            )}
            <Items title="Outstanding deposits" rows={d.deposits} />
            <Items title="Unpresented payments" rows={d.payments} />
            <Items title="Unrecorded statement items" rows={d.unrecorded} statement />
            {d.adjustments.length > 0 && (
              <section className="bank-items" aria-label="Adjustment journals">
                <h4>Adjustment journals</h4>
                <ul>
                  {d.adjustments.map((j) => (
                    <li key={j.id}>
                      <span>
                        {text(j.number)} · {date(j.posting_date)} · {text(j.status).toLowerCase()} ·{' '}
                        {text(j.created_by_name)}
                      </span>
                      <span className="acc-amount">{money(j.amount)}</span>
                    </li>
                  ))}
                </ul>
              </section>
            )}
            {editing && (
              <form className="form-fields" onSubmit={save}>
                <label className="field">
                  <span>Statement end date</span>
                  <input
                    name="endDate"
                    type="date"
                    required
                    max={today()}
                    defaultValue={text(rec.end_date)}
                  />
                </label>
                <label className="field">
                  <span>
                    Statement closing balance<small>Optional</small>
                  </span>
                  <input
                    name="statementBalance"
                    type="number"
                    step="0.01"
                    defaultValue={rec.declared_balance == null ? '' : text(rec.declared_balance)}
                  />
                </label>
                <div className="dialog-footer" style={{ gridColumn: '1 / -1' }}>
                  <button type="button" className="button secondary" onClick={() => setEditing(false)}>
                    Cancel
                  </button>
                  <button className="button primary" disabled={busy}>
                    Save
                  </button>
                </div>
              </form>
            )}
            {error && (
              <div className="form-error" role="alert">
                {error}
              </div>
            )}
            <div className="bank-rec-actions">
              <button type="button" className="button secondary small" onClick={print}>
                <Printer size={14} /> Print
              </button>
              <button type="button" className="button secondary small" onClick={exportCsv}>
                <ArrowDownToLine size={14} /> CSV
              </button>
              {writable && d.can.edit && !editing && (
                <button type="button" className="button secondary small" onClick={() => setEditing(true)}>
                  Edit
                </button>
              )}
              {writable && d.can.delete && (
                <button
                  type="button"
                  className="button secondary small"
                  disabled={busy}
                  onClick={() => act('delete', 'Reconciliation deleted.')}
                >
                  <Trash2 size={14} /> Delete
                </button>
              )}
              {writable && d.can.return && (
                <button type="button" className="button secondary small" onClick={() => setDialog('return')}>
                  <Undo2 size={14} /> Return
                </button>
              )}
              {writable && d.can.reopen && (
                <button type="button" className="button secondary small" onClick={() => setDialog('reopen')}>
                  <RotateCcw size={14} /> Reopen
                </button>
              )}
              {writable && d.can.finalise && (
                <button
                  type="button"
                  className="button primary small"
                  disabled={busy || !zero}
                  title={zero ? undefined : 'The difference must be zero'}
                  onClick={() => act('finalise', 'Reconciliation submitted.')}
                >
                  {busy ? <LoaderCircle className="spin" size={14} /> : <Check size={14} />} Finalise
                </button>
              )}
              {writable && d.can.approve && (
                <button
                  type="button"
                  className="button primary small"
                  disabled={busy}
                  onClick={() => act('approve', 'Reconciliation approved and finalised.')}
                >
                  <Check size={14} /> Approve
                </button>
              )}
            </div>
            <p className="bank-meta">
              Started by {text(rec.created_by_name)}
              {rec.finalised_at
                ? ` · finalised ${date(rec.finalised_at)} by ${text(rec.finalised_by_name)}${
                    rec.approved_by_name ? `, approved by ${text(rec.approved_by_name)}` : ''
                  }`
                : ''}
              {Number(rec.version) > 1 ? ` · version ${text(rec.version)}` : ''}
            </p>
          </div>
        )}
      </QueryState>
      <AnimatePresence>
        {dialog === 'return' && (
          <ReasonDialog
            title="Return the reconciliation"
            subtitle="It goes back to open; the submitter can change it and finalise again."
            action="Return"
            url={`${path}/return`}
            success="Reconciliation returned."
            onClose={() => setDialog(undefined)}
          />
        )}
        {dialog === 'reopen' && (
          <ReasonDialog
            title="Reopen the reconciliation"
            subtitle="Its matched lines are unlocked and can be unmatched or reversed; the finalised version stays in the history."
            action="Reopen"
            url={`${path}/reopen`}
            success="Reconciliation reopened."
            onClose={() => setDialog(undefined)}
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}

function Figure({
  label,
  value,
  strong,
  attention,
}: {
  label: string;
  value: Value;
  strong?: boolean;
  attention?: boolean;
}) {
  return (
    <tr className={strong ? 'total' : undefined}>
      <th scope="row">{label}</th>
      <td className={`acc-amount ${attention ? 'acc-attention' : ''}`}>{money(value)}</td>
    </tr>
  );
}

function Items({ title, rows, statement }: { title: string; rows: Row[]; statement?: boolean }) {
  return (
    <section className="bank-items" aria-label={title}>
      <h4>
        {title} ({rows.length})
      </h4>
      {rows.length === 0 ? (
        <p className="bank-hint">None.</p>
      ) : (
        <ul>
          {rows.slice(0, 100).map((r, i) => (
            <li key={`${r.id ?? r.journal_line_id ?? r.statement_line_id ?? i}`}>
              <span>
                {date(itemDate(r))} · {statement ? text(r.reference ?? r.document) : itemDocument(r)}{' '}
                {text(r.description)}
              </span>
              <span className="acc-amount">{money(r.amount)}</span>
            </li>
          ))}
          {rows.length > 100 && <li className="bank-hint">… {rows.length - 100} more in the CSV.</li>}
        </ul>
      )}
    </section>
  );
}
