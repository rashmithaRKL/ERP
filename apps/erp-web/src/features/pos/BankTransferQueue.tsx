import { useDeferredValue, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AlertTriangle, Clock, LoaderCircle, Search, ShieldAlert } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { Tabs } from '../../motion/motion';
import { hasModule } from '../subscription/modules';
import { BACK_OFFICE, usePosRefresh, useRegisters } from './api';
import {
  accountLabel,
  ageWarning,
  expireOverdue,
  noteProblem,
  rejectTransfer,
  reviewRule,
  TRANSFER_DECIDERS,
  TRANSFER_FILTERS,
  transferKey,
  useTransfers,
  verifyTransfer,
} from './bankTransfer';
import type { BankTransfer, Candidate, Candidates, TransferDetail, TransferFilter } from './bankTransfer';
import { TransferBadge } from './BankTransferTender';
import { Money, PosDialog } from './shared';
import './pos-bank.css';

const when = (iso: unknown) => text(iso).replace('T', ' ').slice(0, 16);

/**
 * V118 Bank transfers tab: Finance (or ADMIN) verifies pending transfers against imported bank credits, rejects them,
 * or expires the overdue ones; sales managers follow them; a cashier sees their own.
 */
export function PosBankTransfers() {
  const { can, user, data, notify } = useWorkspace();
  const decider = can(...TRANSFER_DECIDERS) && hasModule(user, 'FINANCE');
  const [status, setStatus] = useState<TransferFilter>('PENDING');
  const [registerId, setRegisterId] = useState('');
  const [query, setQuery] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [open, setOpen] = useState<BankTransfer | null>(null);
  const [expiring, setExpiring] = useState(false);
  const refresh = usePosRefresh();
  const q = useDeferredValue(query.trim());
  const before = cursors[cursors.length - 1];
  const list = useTransfers({ status, q, registerId, before });
  const state = data?.pos_transfers;
  const counts: Partial<Record<TransferFilter, number>> = {
    PENDING: state?.pending,
    OVERDUE: state?.overdue,
  };
  const reset = () => setCursors(['']);
  return (
    <>
      <Tabs
        label="Transfer status"
        items={TRANSFER_FILTERS.map((filter) => ({ ...filter, count: counts[filter.value] }))}
        value={status}
        onChange={(value) => {
          setStatus(value as TransferFilter);
          reset();
        }}
      />
      <section className="pos-pane-body" aria-label="Bank transfers">
        <div className="pos-toolbar">
          <label className="search-input pos-receipt-search">
            <Search size={16} aria-hidden="true" />
            <input
              type="search"
              aria-label="Search transfer, reference or receipt"
              placeholder="Search transfer, reference or receipt"
              maxLength={100}
              value={query}
              onChange={(event) => {
                setQuery(event.target.value);
                reset();
              }}
            />
          </label>
          {can(...BACK_OFFICE) && (
            <RegisterFilter
              value={registerId}
              onChange={(value) => {
                setRegisterId(value);
                reset();
              }}
            />
          )}
          <span className="pos-spacer" />
          {decider && (
            <button
              type="button"
              className="button secondary small"
              disabled={!state?.overdue}
              title={state?.overdue ? undefined : 'No transfer is past its expiry date'}
              onClick={() => setExpiring(true)}
            >
              Expire overdue
            </button>
          )}
          <button
            type="button"
            className="button secondary small"
            disabled={list.isFetching}
            onClick={() => void list.refetch()}
          >
            Refresh transfers
          </button>
        </div>
        {state && state.overdue > 0 && (
          <p className="pos-bank-warning" role="status">
            <AlertTriangle size={16} aria-hidden="true" />
            {state.overdue} {state.overdue === 1 ? 'transfer is' : 'transfers are'} past the expiry date
            {state.oldest_business_date ? ` (oldest from ${state.oldest_business_date})` : ''}. Check the
            latest bank statement, then verify or expire them.
          </p>
        )}
        {!decider && can(...TRANSFER_DECIDERS) && (
          <p className="pos-muted">Verifying transfers needs the Finance module in this workspace.</p>
        )}
        {list.isPending && <p role="status">Loading transfers…</p>}
        {list.isError && (
          <p role="alert" className="form-error">
            Transfers could not be loaded: {list.error.message}
          </p>
        )}
        {list.data && (
          <TransferList items={list.data.items} userId={user.id} filter={status} onOpen={setOpen} />
        )}
        {list.data && (cursors.length > 1 || list.data.next) && (
          <div className="pos-toolbar">
            <button
              type="button"
              className="button secondary"
              disabled={cursors.length < 2 || list.isFetching}
              onClick={() => setCursors((all) => all.slice(0, -1))}
            >
              Previous page
            </button>
            <button
              type="button"
              className="button secondary"
              disabled={!list.data.next || list.isFetching}
              onClick={() => {
                const next = list.data?.next;
                if (next) setCursors((all) => [...all, next]);
              }}
            >
              Next page
            </button>
          </div>
        )}
      </section>
      {open && (
        <TransferDialog
          transfer={open}
          userId={user.id}
          decider={decider}
          onDone={(message) => {
            notify(message);
            setOpen(null);
          }}
          onClose={() => setOpen(null)}
        />
      )}
      {expiring && (
        <PosDialog
          title="Expire overdue transfers"
          subtitle="Each pending transfer past its expiry date is written off to its loss account. Your own tenders are skipped."
          submit="Expire overdue transfers"
          onClose={() => setExpiring(false)}
          run={async (form, key) => {
            const result = await expireOverdue(text(form.get('note')), key);
            await refresh();
            notify(
              `${result.expired} ${result.expired === 1 ? 'transfer' : 'transfers'} expired` +
                (result.skipped_own ? `; ${result.skipped_own} of your own left for another reviewer.` : '.'),
            );
          }}
        >
          <label>
            Note (optional)
            <input name="note" maxLength={400} autoComplete="off" placeholder="No matching bank credit" />
          </label>
        </PosDialog>
      )}
    </>
  );
}

/** The register filter for the back office (a cashier's list is their own tenders). */
function RegisterFilter({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const registers = useRegisters();
  if (!registers.data || registers.data.items.length < 2) return null;
  return (
    <label className="pos-register-filter">
      Register
      <select value={value} onChange={(event) => onChange(event.target.value)}>
        <option value="">All registers</option>
        {registers.data.items.map((register) => (
          <option key={register.id} value={register.id}>
            {text(register.name)}
          </option>
        ))}
      </select>
    </label>
  );
}

/** The transfers as cards (they stack at 390 px), with their age warning and the reader's own tenders marked. */
export function TransferList({
  items,
  userId,
  filter,
  now = Date.now(),
  onOpen,
}: {
  items: BankTransfer[];
  userId: string;
  filter: TransferFilter;
  now?: number;
  onOpen: (transfer: BankTransfer) => void;
}) {
  if (!items.length)
    return (
      <Empty
        title={filter === 'PENDING' ? 'No transfers waiting' : 'No transfers found'}
        body={
          filter === 'PENDING'
            ? 'Bank transfers taken at the till appear here until Finance verifies them.'
            : 'Change the status, register or search to see other transfers.'
        }
      />
    );
  return (
    <ul className="pos-bank-list">
      {items.map((transfer) => {
        const age = ageWarning(transfer, now);
        const own = transfer.cashier_id === userId;
        return (
          <li key={transfer.id} className={`pos-bank-card age-${age.level}`}>
            <div className="pos-bank-card-head">
              <strong>
                <Money value={transfer.amount} />
              </strong>
              <TransferBadge value={transfer.status} />
              {age.level !== 'none' && (
                <span className={`badge ${age.level === 'overdue' ? 'red' : 'amber'}`}>
                  <i />
                  {age.level === 'overdue' ? 'overdue' : 'waiting'} · {age.label}
                </span>
              )}
            </div>
            <dl>
              <dt>Reference</dt>
              <dd className="pos-bank-mono">{transfer.reference}</dd>
              <dt>Receipt</dt>
              <dd>{transfer.sale_number}</dd>
              <dt>Account</dt>
              <dd>{accountLabel(transfer.bank_name, transfer.account_last4) || '—'}</dd>
              <dt>Register</dt>
              <dd>{transfer.register_name}</dd>
              <dt>Cashier</dt>
              <dd>
                {transfer.cashier_name}
                {own && ' (you)'}
              </dd>
              <dt>Taken</dt>
              <dd>
                <Clock size={13} aria-hidden="true" /> {when(transfer.created_at)}
                {transfer.status === 'PENDING' && ` · expires ${transfer.expires_on}`}
              </dd>
              {transfer.status !== 'PENDING' && transfer.decided_by_name && (
                <>
                  <dt>Decided</dt>
                  <dd>
                    {transfer.decided_by_name} · {transfer.decided_on ?? when(transfer.decided_at)}
                  </dd>
                </>
              )}
            </dl>
            <button
              type="button"
              className="button secondary small"
              aria-label={`Open transfer ${transfer.number}`}
              onClick={() => onOpen(transfer)}
            >
              {transfer.status === 'PENDING' ? 'Review' : 'Details'}
            </button>
          </li>
        );
      })}
    </ul>
  );
}

function TransferDialog({
  transfer,
  userId,
  decider,
  onDone,
  onClose,
}: {
  transfer: BankTransfer;
  userId: string;
  decider: boolean;
  onDone: (message: string) => void;
  onClose: () => void;
}) {
  const refresh = usePosRefresh();
  const key = useRef(newRequestKey());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const id = encodeURIComponent(transfer.id);
  const detail = useQuery({
    queryKey: transferKey('detail', transfer.id),
    queryFn: ({ signal }) =>
      request<TransferDetail>(`/pos/bank-transfers/${id}`, undefined, undefined, { signal }),
  });
  const current = detail.data ?? transfer;
  const allowed = reviewRule(current, userId, decider).allowed && !!detail.data;
  const candidates = useQuery({
    queryKey: transferKey('candidates', transfer.id),
    queryFn: ({ signal }) =>
      request<Candidates>(`/banking/pos-transfers/${id}/candidates`, undefined, undefined, { signal }),
    enabled: allowed,
  });
  async function run(write: (key: string) => Promise<unknown>, message: string) {
    setPending(true);
    setError('');
    try {
      await write(key.current);
      await refresh();
      onDone(message);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <Overlay
      wide
      title={`Bank transfer ${transfer.number}`}
      subtitle={`${transfer.method_name} · ${transfer.register_name}`}
      onClose={() => !pending && onClose()}
      focusFirstField={false}
    >
      {detail.isError && (
        <p role="alert" className="form-error pos-bank-inset">
          The transfer could not be loaded: {detail.error.message}
        </p>
      )}
      <TransferReview
        transfer={current}
        loading={detail.isPending}
        userId={userId}
        decider={decider}
        candidates={candidates.data}
        candidatesLoading={allowed && candidates.isPending}
        candidatesError={candidates.isError ? candidates.error.message : ''}
        pending={pending}
        error={error}
        onVerify={(lineId, note) =>
          void run(
            (k) => verifyTransfer(transfer.id, lineId, note, k),
            `Transfer ${transfer.number} verified.`,
          )
        }
        onReject={(reason) =>
          void run((k) => rejectTransfer(transfer.id, reason, k), `Transfer ${transfer.number} rejected.`)
        }
        onClose={onClose}
      />
    </Overlay>
  );
}

/**
 * The review body: the transfer, the candidate credits (best first), Verify (a note when the reference does not
 * match) and Reject with a reason. The cashier who took the payment sees why they cannot decide it.
 */
export function TransferReview({
  transfer,
  loading = false,
  userId,
  decider,
  candidates,
  candidatesLoading,
  candidatesError,
  pending,
  error,
  now = Date.now(),
  onVerify,
  onReject,
  onClose,
}: {
  transfer: TransferDetail;
  loading?: boolean;
  userId: string;
  decider: boolean;
  candidates: Candidates | undefined;
  candidatesLoading: boolean;
  candidatesError: string;
  pending: boolean;
  error: string;
  now?: number;
  onVerify: (statementLineId: string, note: string) => void;
  onReject: (reason: string) => void;
  onClose: () => void;
}) {
  const rule = reviewRule(transfer, userId, decider);
  const allowed = rule.allowed && !loading;
  const items = candidates?.items ?? [];
  const [chosen, setChosen] = useState('');
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState('');
  const [note, setNote] = useState('');
  const [touched, setTouched] = useState(false);
  const age = ageWarning(transfer, now);
  const selected: Candidate | undefined = items.find((item) => item.id === chosen) ?? items[0];
  const needsNote = !!selected && !selected.reference_matched;
  const reasonProblem = noteProblem(reason);
  const verifyProblem = !selected
    ? 'Choose a bank credit.'
    : needsNote
      ? noteProblem(note, 'note')
      : note.trim()
        ? noteProblem(note, 'note')
        : '';
  return (
    <>
      <div className="pos-form pos-bank-review">
        <dl className="pos-bank-account">
          <dt>Amount</dt>
          <dd>
            <Money value={transfer.amount} />
          </dd>
          <dt>Status</dt>
          <dd>
            <TransferBadge value={transfer.status} />
          </dd>
          <dt>Reference</dt>
          <dd className="pos-bank-mono">{transfer.reference}</dd>
          <dt>Receipt</dt>
          <dd>
            {transfer.sale_number} · business date {transfer.business_date}
          </dd>
          <dt>Account</dt>
          <dd>{accountLabel(transfer.bank_name, transfer.account_last4) || '—'}</dd>
          <dt>Cashier</dt>
          <dd>
            {transfer.cashier_name} · {when(transfer.created_at)}
          </dd>
          {transfer.status === 'PENDING' && (
            <>
              <dt>Expires</dt>
              <dd>{transfer.expires_on}</dd>
            </>
          )}
          {transfer.decided_by_name && (
            <>
              <dt>Decided by</dt>
              <dd>
                {transfer.decided_by_name} · {transfer.decided_on ?? when(transfer.decided_at)}
              </dd>
            </>
          )}
          {transfer.note && (
            <>
              <dt>Note</dt>
              <dd>{transfer.note}</dd>
            </>
          )}
          {transfer.statement_line && (
            <>
              <dt>Bank credit</dt>
              <dd>
                <Money value={transfer.statement_line.amount} /> · {transfer.statement_line.txn_date} ·{' '}
                {transfer.statement_line.reference || transfer.statement_line.description}
              </dd>
            </>
          )}
          {transfer.entry_reference && (
            <>
              <dt>Journal</dt>
              <dd>{transfer.entry_reference}</dd>
            </>
          )}
        </dl>
        {loading && <p role="status">Loading the transfer…</p>}
        {age.level !== 'none' && (
          <p className="pos-bank-warning" role="status">
            <AlertTriangle size={16} aria-hidden="true" /> Waiting {age.label}.{' '}
            {age.level === 'overdue'
              ? `It passed its expiry date (${transfer.expires_on}). Check the bank, then verify or expire it.`
              : 'Import the latest bank statement in Banking if the credit is missing.'}
          </p>
        )}
        {!loading && !rule.allowed && rule.reason === 'self' && (
          <p className="pos-bank-block" role="note">
            <ShieldAlert size={16} aria-hidden="true" /> {rule.message}
          </p>
        )}
        {!loading && !rule.allowed && rule.reason === 'role' && <p className="pos-muted">{rule.message}</p>}
        {allowed && !rejecting && (
          <fieldset className="pos-bank-credits">
            <legend>Matching bank credits</legend>
            {candidates && (
              <p className="pos-muted">
                Unmatched credits from {candidates.window.from} to {candidates.window.to} within{' '}
                <Money value={candidates.tolerance} dash={false} />.
              </p>
            )}
            {candidatesLoading && <p role="status">Looking for bank credits…</p>}
            {candidatesError && (
              <p role="alert" className="form-error">
                Bank credits could not be loaded: {candidatesError}
              </p>
            )}
            {candidates && !items.length && (
              <p className="pos-muted">
                No imported credit matches yet. Import the latest statement in Accounting, Banking, or reject
                the transfer if the customer did not pay.
              </p>
            )}
            {items.map((item) => (
              <label key={item.id} className="pos-bank-credit">
                <input
                  type="radio"
                  name="credit"
                  value={item.id}
                  checked={selected?.id === item.id}
                  disabled={pending}
                  onChange={() => setChosen(item.id)}
                />
                <span>
                  <strong>
                    <Money value={item.amount} />
                  </strong>{' '}
                  · {item.txn_date} · score {item.score}
                  <small>
                    {item.reference || item.description || 'No reference'}
                    {' · '}
                    {item.reference_matched ? 'reference matches' : 'reference differs'}
                    {' · '}
                    {Number(item.difference) === 0 ? (
                      'exact amount'
                    ) : (
                      <>
                        difference <Money value={item.difference} />
                      </>
                    )}
                  </small>
                </span>
              </label>
            ))}
            {selected && (
              <label>
                {needsNote ? 'Note (required: the reference differs)' : 'Note (optional)'}
                <input
                  value={note}
                  maxLength={400}
                  autoComplete="off"
                  disabled={pending}
                  aria-invalid={needsNote && !!verifyProblem}
                  onChange={(event) => setNote(event.target.value)}
                />
              </label>
            )}
          </fieldset>
        )}
        {rejecting && (
          <label>
            Reason for rejecting
            <textarea
              rows={3}
              maxLength={400}
              value={reason}
              disabled={pending}
              aria-invalid={touched && !!reasonProblem}
              onChange={(event) => setReason(event.target.value)}
              onBlur={() => setTouched(true)}
              autoFocus
            />
            {touched && reasonProblem && <small className="form-error">{reasonProblem}</small>}
          </label>
        )}
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
      </div>
      <div className="dialog-footer">
        {rejecting ? (
          <>
            <button
              type="button"
              className="button secondary"
              disabled={pending}
              onClick={() => setRejecting(false)}
            >
              Back
            </button>
            <button
              type="button"
              className="button danger"
              disabled={pending || !!reasonProblem}
              onClick={() => onReject(reason.trim())}
            >
              {pending && <LoaderCircle className="spin" size={15} />}
              Reject transfer
            </button>
          </>
        ) : (
          <>
            <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
              Close
            </button>
            {allowed && (
              <>
                <button
                  type="button"
                  className="button secondary"
                  disabled={pending}
                  onClick={() => setRejecting(true)}
                >
                  Reject…
                </button>
                <button
                  type="button"
                  className="button primary"
                  disabled={pending || !!verifyProblem}
                  title={verifyProblem || undefined}
                  onClick={() => selected && onVerify(selected.id, note)}
                >
                  {pending && <LoaderCircle className="spin" size={15} />}
                  Verify against this credit
                </button>
              </>
            )}
          </>
        )}
      </div>
    </>
  );
}
