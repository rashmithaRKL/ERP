import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { useRegisters } from '../pos/api';
import { posMoney } from '../pos/money';
import {
  batchProblem,
  recordCardSettlement,
  useCardPreview,
  useCardSettlements,
  usePaymentsRefresh,
} from './api';
import { colomboToday } from './OnlinePayments';
import './payments.css';

/**
 * Point of sale → Card settlements (V127): the card terminal's end-of-day batch of a register against the till's card
 * payments of that day. A difference needs a note and shows in the daily reconciliation (Accounting); a recount
 * supersedes the earlier record. Terminal integration (ECR) is not connected: the batch is typed from the slip.
 */
export function CardSettlementsView() {
  const { notify } = useWorkspace();
  const registers = useRegisters();
  const items = registers.data?.items ?? [];
  const [registerId, setRegisterId] = useState('');
  const [day, setDay] = useState(colomboToday());
  const rid = registerId || items[0]?.id || '';
  const preview = useCardPreview(rid, day);
  const history = useCardSettlements(rid, !!rid);
  const refresh = usePaymentsRefresh();
  const key = useRef(newRequestKey());
  const [form, setForm] = useState({ terminalId: '', batchNumber: '', total: '', count: '', note: '' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const till = Math.round(Number(preview.data?.till_total ?? 0) * 100);
  const batch = Math.round(Number(form.total || 0) * 100);
  const differs = form.total !== '' && batch !== till;
  const problem = batchProblem({ ...form, differs });
  const set = (changes: Partial<typeof form>) => {
    key.current = newRequestKey();
    setForm((f) => ({ ...f, ...changes }));
  };
  async function submit(e: FormEvent) {
    e.preventDefault();
    if (problem || !rid) return;
    setBusy(true);
    setError('');
    try {
      const out = await recordCardSettlement(
        {
          registerId: rid,
          businessDate: day,
          terminalId: form.terminalId.trim(),
          batchNumber: form.batchNumber.trim(),
          batchTotal: form.total.trim(),
          batchCount: Number(form.count),
          note: form.note.trim() || null,
        },
        key.current,
      );
      key.current = newRequestKey();
      await refresh();
      notify(
        out.status === 'MATCHED' ? 'Card batch matches the till.' : 'Card batch recorded with a difference.',
      );
      setForm({ terminalId: form.terminalId, batchNumber: '', total: '', count: '', note: '' });
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  if (registers.data && !items.length)
    return <Empty title="No registers" body="Add a register before recording card terminal batches." />;
  const current = preview.data?.current;
  return (
    <div className="panel pay-log">
      <header className="panel-heading">
        <h2>Card settlements</h2>
      </header>
      <form
        className="pay-fields pay-batch"
        onSubmit={(e) => void submit(e)}
        aria-label="Card terminal batch"
      >
        <label>
          Register
          <select value={rid} onChange={(e) => setRegisterId(e.target.value)}>
            {items.map((r) => (
              <option key={text(r.id)} value={text(r.id)}>
                {text(r.code)} · {text(r.name)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Business day
          <input type="date" value={day} max={colomboToday()} onChange={(e) => setDay(e.target.value)} />
        </label>
        <p className="pay-till" role="status">
          Till card payments: <strong>{posMoney(preview.data?.till_total ?? 0)}</strong> in{' '}
          {preview.data?.till_count ?? 0} payments
          {preview.data?.terminals.length ? ` · terminals ${preview.data.terminals.join(', ')}` : ''}
          {current ? ` · recorded ${text(current.number)} (${text(current.status).toLowerCase()})` : ''}
        </p>
        <label>
          Terminal ID
          <input
            value={form.terminalId}
            maxLength={20}
            list="pay-terminals"
            onChange={(e) => set({ terminalId: e.target.value })}
          />
          <datalist id="pay-terminals">
            {preview.data?.terminals.map((t) => (
              <option key={t} value={t} />
            ))}
          </datalist>
        </label>
        <label>
          Batch number
          <input
            value={form.batchNumber}
            maxLength={20}
            onChange={(e) => set({ batchNumber: e.target.value })}
          />
        </label>
        <label>
          Batch total
          <input inputMode="decimal" value={form.total} onChange={(e) => set({ total: e.target.value })} />
        </label>
        <label>
          Payments in the batch
          <input inputMode="numeric" value={form.count} onChange={(e) => set({ count: e.target.value })} />
        </label>
        {differs && (
          <label>
            Why the batch differs by {posMoney((batch - till) / 100)}
            <input value={form.note} maxLength={400} onChange={(e) => set({ note: e.target.value })} />
          </label>
        )}
        {(error || (problem && form.total)) && (
          <p className="form-error" role="alert">
            {error || problem}
          </p>
        )}
        <div className="dialog-footer">
          <button className="button primary" disabled={busy || !!problem || !rid}>
            {busy && <LoaderCircle className="spin" size={15} />}
            {current ? 'Record recount' : 'Record batch'}
          </button>
        </div>
      </form>
      {history.data && history.data.items.length > 0 && (
        <table className="pay-table">
          <thead>
            <tr>
              <th>Day</th>
              <th>Terminal · batch</th>
              <th className="num">Batch</th>
              <th className="num">Till</th>
              <th className="num">Difference</th>
              <th>Status</th>
            </tr>
          </thead>
          <tbody>
            {history.data.items.map((c) => (
              <tr key={c.id} className={c.status === 'SUPERSEDED' ? 'pay-superseded' : undefined}>
                <td>{text(c.business_date)}</td>
                <td>
                  {c.terminal_id} · {c.batch_number}
                </td>
                <td className="num">{posMoney(c.batch_total)}</td>
                <td className="num">{posMoney(c.till_total)}</td>
                <td className="num">{posMoney(c.difference)}</td>
                <td>
                  <span
                    className={`badge ${c.status === 'MATCHED' ? 'teal' : c.status === 'DIFFERENCE' ? 'red' : 'gray'}`}
                  >
                    <i />
                    {c.status === 'MATCHED'
                      ? 'Matched'
                      : c.status === 'DIFFERENCE'
                        ? 'Difference'
                        : 'Recounted'}
                  </span>{' '}
                  {c.note && <span className="pos-muted">{c.note}</span>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}
