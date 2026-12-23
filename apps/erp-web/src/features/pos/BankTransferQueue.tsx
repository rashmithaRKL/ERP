import { useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AlertTriangle, Clock, LoaderCircle, ShieldAlert } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Value } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { Tabs } from '../../motion/motion';
import { usePosRefresh } from './api';
import {
  ageWarning,
  BANK_REVIEWERS,
  rankCredits,
  rejectReasonProblem,
  rejectTransfer,
  reviewRule,
  transferKey,
  useTransfers,
  verifyTransfer,
} from './bankTransfer';
import type { BankCredit, BankTransfer, TransferStatus } from './bankTransfer';
import { TransferBadge } from './BankTransferTender';
import { Money } from './shared';
import './pos-bank.css';

const filters: { value: TransferStatus | 'ALL'; label: string }[] = [
  { value: 'PENDING', label: 'Pending' },
  { value: 'VERIFIED', label: 'Verified' },
  { value: 'REJECTED', label: 'Rejected' },
  { value: 'ALL', label: 'All transfers' },
];

const when = (iso: unknown) => text(iso).replace('T', ' ').slice(0, 16);

/** V118 Bank transfers tab: pending bank tenders for Finance or a POS manager to verify or reject. */
export function PosBankTransfers() {
  const { can, user } = useWorkspace();
  const reviewer = can(...BANK_REVIEWERS);
  const [status, setStatus] = useState<TransferStatus | 'ALL'>('PENDING');
  const [cursors, setCursors] = useState(['']);
  const [open, setOpen] = useState<BankTransfer | null>(null);
  const after = cursors[cursors.length - 1];
  const list = useTransfers(status, reviewer, after);
  const counts = list.data?.counts;
  if (!reviewer)
    return <Empty title="Finance access required" body="Finance or a POS manager verifies bank transfers." />;
  return (
    <>
      <Tabs
        label="Transfer status"
        items={filters.map((filter) => ({
          ...filter,
          count: filter.value === 'PENDING' ? counts?.pending : undefined,
        }))}
        value={status}
        onChange={(value) => {
          setStatus(value as TransferStatus | 'ALL');
          setCursors(['']);
        }}
      />
      <section className="pos-pane-body" aria-label="Bank transfers">
        <div className="pos-toolbar">
          <p className="pos-muted">
            Match each pending transfer to an imported bank credit. Import statements in Accounting, Banking.
          </p>
          <span className="pos-spacer" />
          <button
            type="button"
            className="button secondary small"
            disabled={list.isFetching}
            onClick={() => void list.refetch()}
          >
            Refresh transfers
          </button>
        </div>
        {counts?.overdue ? (
          <p className="pos-bank-warning" role="status">
            <AlertTriangle size={16} aria-hidden="true" /> {counts.overdue}{' '}
            {counts.overdue === 1 ? 'transfer has' : 'transfers have'} waited more than three days.
          </p>
        ) : null}
        {list.isPending && <p role="status">Loading transfers…</p>}
        {list.isError && (
          <p role="alert" className="form-error">
            Transfers could not be loaded: {list.error.message}
          </p>
        )}
        {list.data && (
          <TransferList
            items={list.data.items}
            userId={user.id}
            status={status}
            onOpen={(transfer) => setOpen(transfer)}
          />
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
        <ReviewTransfer transfer={open} userId={user.id} reviewer={reviewer} onClose={() => setOpen(null)} />
      )}
    </>
  );
}

/** The transfers as cards (they stack at 390 px), with their age warning and the reviewer's own-payment block. */
export function TransferList({
  items,
  userId,
  status,
  now = Date.now(),
  onOpen,
}: {
  items: BankTransfer[];
  userId: string;
  status: TransferStatus | 'ALL';
  now?: number;
  onOpen: (transfer: BankTransfer) => void;
}) {
  if (!items.length)
    return (
      <Empty
        title={status === 'PENDING' ? 'No transfers waiting' : 'No transfers found'}
        body={
          status === 'PENDING'
            ? 'Bank transfers taken at the till appear here until they are verified.'
            : 'Change the status filter to see other transfers.'
        }
      />
    );
  return (
    <ul className="pos-bank-list">
      {items.map((transfer) => {
        const age = ageWarning(transfer, now);
        const own = transfer.requested_by === userId;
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
              <dd>{text(transfer.receipt_number) || '—'}</dd>
              <dt>Register</dt>
              <dd>{transfer.register_name}</dd>
              <dt>Taken by</dt>
              <dd>
                {text(transfer.requested_by_name) || '—'}
                {own && ' (you)'}
              </dd>
              <dt>Taken</dt>
              <dd>
                <Clock size={13} aria-hidden="true" /> {when(transfer.created_at)}
                {transfer.status === 'PENDING' && ` · ${age.label} ago`}
              </dd>
              {transfer.decision_reason && (
                <>
                  <dt>Reason</dt>
                  <dd>{transfer.decision_reason}</dd>
                </>
              )}
            </dl>
            <button
              type="button"
              className="button secondary small"
              aria-label={`${transfer.status === 'PENDING' ? 'Review' : 'Open'} transfer ${transfer.reference}`}
              onClick={() => onOpen(transfer)}
            >
              {transfer.status === 'PENDING' ? 'Review' : 'Open'}
            </button>
          </li>
        );
      })}
    </ul>
  );
}

type TransferDetail = { transfer?: BankTransfer; suggestions?: BankCredit[]; tolerance?: Value };

function ReviewTransfer({
  transfer,
  userId,
  reviewer,
  onClose,
}: {
  transfer: BankTransfer;
  userId: string;
  reviewer: boolean;
  onClose: () => void;
}) {
  const refresh = usePosRefresh();
  const key = useRef(newRequestKey());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const detail = useQuery({
    queryKey: transferKey('detail', transfer.id),
    queryFn: ({ signal }) =>
      request<TransferDetail>(
        `/pos/bank-transfers/${encodeURIComponent(transfer.id)}`,
        undefined,
        undefined,
        { signal },
      ),
    enabled: transfer.status === 'PENDING',
  });
  const current = detail.data?.transfer ?? transfer;
  async function run(write: (key: string) => Promise<unknown>) {
    setPending(true);
    setError('');
    try {
      await write(key.current);
      await refresh();
      onClose();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <Overlay
      wide
      title={`Bank transfer ${current.reference}`}
      subtitle={`${current.method_name} · ${current.register_name}`}
      onClose={() => !pending && onClose()}
      focusFirstField={false}
    >
      <TransferReview
        transfer={current}
        userId={userId}
        reviewer={reviewer}
        credits={detail.data?.suggestions ?? current.suggestions ?? []}
        creditsLoading={detail.isPending && transfer.status === 'PENDING'}
        creditsError={detail.isError ? detail.error.message : ''}
        tolerance={detail.data?.tolerance ?? 0}
        pending={pending}
        error={error}
        onVerify={(lineId) => void run((k) => verifyTransfer(current.id, lineId, k))}
        onReject={(reason) => void run((k) => rejectTransfer(current.id, reason, k))}
        onClose={onClose}
      />
    </Overlay>
  );
}

/**
 * The review body: the transfer, the suggested bank credits within the tolerance (best first) and the verify and
 * reject actions. The cashier who took the payment sees why they cannot verify it.
 */
export function TransferReview({
  transfer,
  userId,
  reviewer,
  credits,
  creditsLoading,
  creditsError,
  tolerance,
  pending,
  error,
  now = Date.now(),
  onVerify,
  onReject,
  onClose,
}: {
  transfer: BankTransfer;
  userId: string;
  reviewer: boolean;
  credits: BankCredit[];
  creditsLoading: boolean;
  creditsError: string;
  tolerance: Value;
  pending: boolean;
  error: string;
  now?: number;
  onVerify: (statementLineId: string) => void;
  onReject: (reason: string) => void;
  onClose: () => void;
}) {
  const rule = reviewRule(transfer, userId, reviewer);
  const matches = rankCredits(transfer, credits, tolerance);
  const [chosen, setChosen] = useState('');
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState('');
  const [touched, setTouched] = useState(false);
  const age = ageWarning(transfer, now);
  const selected = matches.some((match) => match.credit.statement_line_id === chosen)
    ? chosen
    : (matches[0]?.credit.statement_line_id ?? '');
  const reasonProblem = rejectReasonProblem(reason);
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
          <dt>Receipt</dt>
          <dd>{text(transfer.receipt_number) || '—'}</dd>
          <dt>Taken by</dt>
          <dd>
            {text(transfer.requested_by_name) || '—'} · {when(transfer.created_at)}
          </dd>
          {transfer.reviewed_by_name && (
            <>
              <dt>Reviewed by</dt>
              <dd>
                {transfer.reviewed_by_name} · {when(transfer.reviewed_at)}
              </dd>
            </>
          )}
          {transfer.decision_reason && (
            <>
              <dt>Reason</dt>
              <dd>{transfer.decision_reason}</dd>
            </>
          )}
        </dl>
        {age.level !== 'none' && (
          <p className="pos-bank-warning" role="status">
            <AlertTriangle size={16} aria-hidden="true" /> Waiting {age.label}.{' '}
            {age.level === 'overdue'
              ? 'Check the bank and contact the customer if the credit has not arrived.'
              : 'Import the latest bank statement if the credit is missing.'}
          </p>
        )}
        {!rule.allowed && rule.reason !== 'status' && (
          <p className="pos-bank-block" role="note">
            <ShieldAlert size={16} aria-hidden="true" /> {rule.message}
          </p>
        )}
        {transfer.status === 'PENDING' && rule.allowed && !rejecting && (
          <fieldset className="pos-bank-credits">
            <legend>Matching bank credits</legend>
            {creditsLoading && <p role="status">Looking for bank credits…</p>}
            {creditsError && (
              <p role="alert" className="form-error">
                Bank credits could not be loaded: {creditsError}
              </p>
            )}
            {!creditsLoading && !creditsError && !matches.length && (
              <p className="pos-muted">
                No imported credit matches this amount and reference yet. Import the latest statement in
                Banking, or reject the transfer if the customer did not pay.
              </p>
            )}
            {matches.map(({ credit, exactAmount, reference }) => (
              <label key={credit.statement_line_id} className="pos-bank-credit">
                <input
                  type="radio"
                  name="credit"
                  value={credit.statement_line_id}
                  checked={selected === credit.statement_line_id}
                  disabled={pending}
                  onChange={() => setChosen(credit.statement_line_id)}
                />
                <span>
                  <strong>
                    <Money value={credit.amount} />
                  </strong>{' '}
                  · {credit.date}
                  {credit.bank_account_name && ` · ${credit.bank_account_name}`}
                  <small>
                    {credit.reference || text(credit.description) || 'No reference'}
                    {' · '}
                    {reference ? 'reference matches' : 'reference differs'}
                    {' · '}
                    {exactAmount ? 'exact amount' : 'within tolerance'}
                  </small>
                </span>
              </label>
            ))}
          </fieldset>
        )}
        {rejecting && (
          <label>
            Reason for rejecting
            <textarea
              rows={3}
              maxLength={200}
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
            {rule.allowed && (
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
                  disabled={pending || !selected}
                  onClick={() => onVerify(selected)}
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
