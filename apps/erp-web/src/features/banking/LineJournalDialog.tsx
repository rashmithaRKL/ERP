import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, num, text, today } from '../../lib/format';
import { useWorkspace } from '../../app/workspace';
import { useChart } from '../accounting/api';
import { useBankingCommand } from './api';

/**
 * A manual journal for an unmatched statement line (V80): a bank charge (Dr BANK_CHARGES), interest received (Cr
 * INTEREST_INCOME) or another account. It is created and submitted under the manual-journal approval policy; the
 * statement line matches itself when the journal posts.
 */
export function LineJournalDialog({ line, onClose }: { line: Row; onClose: () => void }) {
  const amount = num(line.amount);
  const [kind, setKind] = useState(amount < 0 ? 'CHARGE' : 'INTEREST');
  const chart = useChart();
  const { notify } = useWorkspace();
  const { run, busy } = useBankingCommand();
  const key = useRef(crypto.randomUUID());
  const [error, setError] = useState('');
  const accounts = (chart.data?.items ?? []).filter((a) => a.postable && a.active && a.code !== 'BANK');

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    setError('');
    try {
      const result = await run<{ number: string; status: string; matched: boolean }>(
        `/banking/statement-lines/${encodeURIComponent(line.id)}/journal`,
        {
          kind,
          account: kind === 'OTHER' ? v.account : null,
          postingDate: v.postingDate || null,
          narration: v.narration || null,
        },
        key.current,
      );
      notify(
        result.matched
          ? `Journal ${result.number} posted; the statement line is matched.`
          : `Journal ${result.number} awaits approval; the line matches when it posts.`,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title="Record a journal for this line"
      subtitle={`${date(line.txn_date)} · ${money(line.amount)} · ${text(line.description)}`}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Kind</span>
            <select value={kind} onChange={(e) => setKind(e.target.value)}>
              <option value="CHARGE" disabled={amount > 0}>
                Bank charge (BANK_CHARGES)
              </option>
              <option value="INTEREST" disabled={amount < 0}>
                Interest received (INTEREST_INCOME)
              </option>
              <option value="OTHER">Another account</option>
            </select>
          </label>
          {kind === 'OTHER' && (
            <label className="field">
              <span>Account</span>
              <select name="account" required>
                {accounts.map((a) => (
                  <option key={a.id} value={a.code}>
                    {a.code} · {a.name}
                  </option>
                ))}
              </select>
            </label>
          )}
          <label className="field">
            <span>
              Posting date<small>Default: the statement date</small>
            </span>
            <input name="postingDate" type="date" max={today()} defaultValue={text(line.txn_date)} />
          </label>
          <label className="field" style={{ gridColumn: '1 / -1' }}>
            <span>
              Narration<small>Optional</small>
            </span>
            <input name="narration" maxLength={400} placeholder={text(line.description)} />
            <em>
              The journal follows the manual-journal approval policy: it posts now, or when a second person
              approves it. The statement line is matched when it posts.
            </em>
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
            Record journal
          </button>
        </div>
      </form>
    </Overlay>
  );
}
