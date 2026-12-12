import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { money, text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { BANKING, useBankAccount, useBankingCommand } from './api';

/**
 * Registers a bank ledger account for reconciliation (`id` empty) or edits one: bank name, account number (only the
 * last four digits are kept), opening reconciled date and balance (fixed once a reconciliation was finalised).
 */
export function BankAccountDialog({
  id,
  onClose,
  onSaved,
}: {
  id?: string;
  onClose: () => void;
  onSaved?: (id: string) => void;
}) {
  const editing = !!id;
  const existing = useBankAccount(id ?? '');
  const eligible = useQuery({
    queryKey: [BANKING, 'eligible'],
    queryFn: () => request<{ items: Row[]; currency: string }>('/banking/eligible-accounts'),
    enabled: !editing,
  });
  const { run, busy } = useBankingCommand();
  const key = useRef(crypto.randomUUID());
  const [error, setError] = useState('');
  const [gl, setGl] = useState('');
  const a = existing.data;
  const options = eligible.data?.items ?? [];
  const chosen = options.find((o) => o.id === (gl || options[0]?.id));

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    setError('');
    try {
      if (editing) {
        await run(
          `/banking/accounts/${encodeURIComponent(id!)}`,
          {
            bankName: v.bankName,
            accountNumber: v.accountNumber || null,
            openingDate: v.openingDate ?? a?.openingDate,
            openingBalance: v.openingBalance ?? a?.openingBalance,
            active: v.active === 'on',
          },
          key.current,
          'Bank account saved.',
        );
      } else {
        const created = await run<{ id: string }>(
          '/banking/accounts',
          {
            glAccountId: v.glAccountId,
            bankName: v.bankName,
            accountNumber: v.accountNumber,
            openingDate: v.openingDate,
            openingBalance: v.openingBalance || '0',
          },
          key.current,
          'Bank account registered.',
        );
        onSaved?.(created.id);
      }
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const locked = editing && !!a?.hasFinalised;
  return (
    <Overlay
      title={editing ? 'Edit bank account' : 'Register bank account'}
      subtitle="Only the last four digits of the account number are kept."
      onClose={() => !busy && onClose()}
    >
      <QueryState
        pending={editing ? existing.isPending : eligible.isPending}
        error={editing ? existing.error : eligible.error}
        retry={() => (editing ? existing.refetch() : eligible.refetch())}
      >
        {!editing && options.length === 0 ? (
          <div className="form-fields">
            <p style={{ gridColumn: '1 / -1' }}>
              Every bank ledger account is already registered. Add a bank account under the BANK header in the
              chart of accounts first.
            </p>
            <div className="dialog-footer" style={{ gridColumn: '1 / -1' }}>
              <button type="button" className="button secondary" onClick={onClose}>
                Close
              </button>
            </div>
          </div>
        ) : (
          <form onSubmit={submit}>
            <div className="form-fields">
              {!editing && (
                <label className="field" style={{ gridColumn: '1 / -1' }}>
                  <span>Ledger account</span>
                  <select
                    name="glAccountId"
                    value={gl || options[0]?.id}
                    onChange={(e) => setGl(e.target.value)}
                  >
                    {options.map((o) => (
                      <option key={o.id} value={o.id}>
                        {text(o.code)} · {text(o.name)} ({money(o.balance)})
                      </option>
                    ))}
                  </select>
                  <em>
                    Workspace currency {eligible.data?.currency}; book balance today {money(chosen?.balance)}.
                  </em>
                </label>
              )}
              <label className="field">
                <span>Bank name</span>
                <input name="bankName" required maxLength={120} defaultValue={a?.bankName ?? ''} />
              </label>
              <label className="field">
                <span>Account number{editing && <small>Leave blank to keep ··{a?.accountLast4}</small>}</span>
                <input
                  name="accountNumber"
                  required={!editing}
                  inputMode="numeric"
                  pattern="[0-9 \-]{4,40}"
                  autoComplete="off"
                  title="Digits, spaces or dashes; at least four digits"
                />
              </label>
              <label className="field">
                <span>Opening reconciled date</span>
                <input
                  name="openingDate"
                  type="date"
                  required
                  max={today()}
                  disabled={locked}
                  defaultValue={a?.openingDate ?? today()}
                />
              </label>
              <label className="field">
                <span>Opening reconciled balance</span>
                <input
                  name="openingBalance"
                  type="number"
                  step="0.01"
                  required
                  disabled={locked}
                  defaultValue={text(a?.openingBalance ?? chosen?.balance ?? '0')}
                />
                <em>
                  {locked
                    ? 'Fixed: a reconciliation was finalised.'
                    : 'The balance on the bank statement at the end of the opening date.'}
                </em>
              </label>
              {editing && (
                <label className="inv-check">
                  <input type="checkbox" name="active" defaultChecked={a?.active} /> Active
                </label>
              )}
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
                {editing ? 'Save' : 'Register'}
              </button>
            </div>
          </form>
        )}
      </QueryState>
    </Overlay>
  );
}
