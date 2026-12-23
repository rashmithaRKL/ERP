import { useState } from 'react';
import { Copy, Landmark } from 'lucide-react';
import { text } from '../../lib/format';
import { TRANSFER_STATUS } from './bankTransfer';
import type { TransferStatus } from './bankTransfer';
import { posCents } from './money';
import './pos-bank.css';

/** A transfer's verification state as a badge (pending in amber, verified in teal, rejected in red). */
export function TransferBadge({ value }: { value: unknown }) {
  const status = TRANSFER_STATUS[text(value) as TransferStatus];
  if (!status) return <span className="pos-muted">—</span>;
  return (
    <span className={`badge ${status.tone}`}>
      <i />
      {status.label}
    </span>
  );
}

/**
 * V118 checkout: the shop's account and the reference the customer quotes on a bank transfer. The sale completes
 * with the payment pending until Finance verifies the credit.
 */
export function BankTransferTender({
  amount,
  account,
  reference,
}: {
  amount: bigint;
  account: { holder: string; bank: string; number: string };
  reference: string;
}) {
  const [copied, setCopied] = useState('');
  async function copy(label: string, value: string) {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(label);
    } catch {
      setCopied('');
    }
  }
  const missing = !account.number;
  return (
    <div className="pos-bank-tender" role="group" aria-label="Bank transfer details">
      <p className="pos-bank-ask">
        <Landmark size={16} aria-hidden="true" /> Ask the customer to transfer{' '}
        <strong>{posCents(amount)}</strong>
        {missing ? '.' : ' to:'}
      </p>
      {missing ? (
        <p className="pos-bank-warning" role="alert">
          No bank account is set for this method. Ask a POS administrator to set one in Registers &amp;
          payments.
        </p>
      ) : (
        <dl className="pos-bank-account">
          {account.holder && (
            <>
              <dt>Account name</dt>
              <dd>{account.holder}</dd>
            </>
          )}
          {account.bank && (
            <>
              <dt>Bank</dt>
              <dd>{account.bank}</dd>
            </>
          )}
          <dt>Account number</dt>
          <dd>
            <span className="pos-bank-mono">{account.number}</span>
            <button
              type="button"
              className="icon-button"
              aria-label="Copy account number"
              onClick={() => void copy('account', account.number)}
            >
              <Copy size={15} />
            </button>
          </dd>
          <dt>Reference to quote</dt>
          <dd>
            <span className="pos-bank-mono pos-bank-ref">{reference}</span>
            <button
              type="button"
              className="icon-button"
              aria-label="Copy reference"
              onClick={() => void copy('reference', reference)}
            >
              <Copy size={15} />
            </button>
          </dd>
        </dl>
      )}
      <p className="pos-bank-note" aria-live="polite">
        {copied
          ? `${copied === 'account' ? 'Account number' : 'Reference'} copied.`
          : 'The sale completes now. The receipt shows this payment as pending verification until Finance matches the bank credit.'}
      </p>
    </div>
  );
}
