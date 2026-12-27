import { useState } from 'react';
import { Copy, Landmark } from 'lucide-react';
import { text } from '../../lib/format';
import { accountLabel, TRANSFER_STATUS } from './bankTransfer';
import type { TransferMethod, TransferStatus } from './bankTransfer';
import { posCents } from './money';
import './pos-bank.css';
import { useLocale } from '../i18n/LocaleProvider';

/** A transfer's status as a badge (pending amber, verified teal, rejected or expired red, refunded gray). */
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
 * V118 checkout: the shop's account, the hint and the suggested reference for a bank transfer. The reference field on
 * the tender stays editable (the customer may quote something else); the sale completes with the payment pending.
 */
export function BankTransferTender({
  amount,
  method,
  onUseSuggestion,
}: {
  amount: bigint;
  method: TransferMethod;
  onUseSuggestion?: (reference: string) => void;
}) {
  const { t } = useLocale();
  const [copied, setCopied] = useState(false);
  const suggestion = method.suggested_reference;
  async function copy(value: string) {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  }
  return (
    <div className="pos-bank-tender" role="group" aria-label={t('Bank transfer details')}>
      <p className="pos-bank-ask">
        <Landmark size={16} aria-hidden="true" /> {t('Ask the customer to transfer')}{' '}
        <strong>{posCents(amount)}</strong> {t('to:')}
      </p>
      <dl className="pos-bank-account">
        <dt>{t('Account')}</dt>
        <dd>{accountLabel(method.bank_name, method.account_last4) || '—'}</dd>
        {method.reference_hint && (
          <>
            <dt>{t('Instructions')}</dt>
            <dd>{method.reference_hint}</dd>
          </>
        )}
        {suggestion && (
          <>
            <dt>{t('Reference to quote')}</dt>
            <dd>
              <span className="pos-bank-mono pos-bank-ref">{suggestion}</span>
              <button
                type="button"
                className="icon-button"
                aria-label={t('Copy reference')}
                onClick={() => void copy(suggestion)}
              >
                <Copy size={15} />
              </button>
              {onUseSuggestion && (
                <button
                  type="button"
                  className="button secondary small"
                  onClick={() => onUseSuggestion(suggestion)}
                >
                  {t('Use this reference')}
                </button>
              )}
            </dd>
          </>
        )}
      </dl>
      <p className="pos-bank-note" aria-live="polite">
        {copied
          ? t('Reference copied.')
          : t(
              'Enter the reference the customer used. The receipt shows this payment as pending verification until Finance matches the bank credit.',
            )}
      </p>
    </div>
  );
}
