import { useRef, useState } from 'react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { RequestError } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { printReceipt } from './printer/printing';
import type { PendingReceipt, Receipt } from './api';
import { receiptHtml } from './receipt';
import { SendReceipt } from './SendReceipt';
import { Money } from './shared';
import { useLocale } from '../i18n/LocaleProvider';

type Action = 'PRINT' | 'PRINTED' | 'NO_RECEIPT';

export function ReceiptRecovery({
  receipt,
  open,
  online,
  onClose,
  onResolved,
}: {
  receipt: PendingReceipt;
  open: boolean;
  online: boolean;
  onClose: () => void;
  onResolved: (message: string) => void;
}) {
  const { t } = useLocale();
  const [attempts, setAttempts] = useState(receipt.print_attempts);
  const [busy, setBusy] = useState(false);
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const sending = useRef(false);
  // Keep the original request and key when the server may have processed it but its reply was lost.
  const retry = useRef<{ action: Action; reason?: string; key: string } | null>(null);
  const count = Math.max(attempts, receipt.print_attempts);

  async function submit(action: Action) {
    if (sending.current || !online || (retry.current && retry.current.action !== action)) return;
    sending.current = true;
    setBusy(true);
    setError('');
    const command = retry.current ?? {
      action,
      key: newRequestKey(),
      reason: action === 'NO_RECEIPT' && count ? reason.trim() || undefined : undefined,
    };
    retry.current = command;
    try {
      const result = await request<Receipt>(
        `/pos/sales/${encodeURIComponent(receipt.id)}/print`,
        { action: command.action, reason: command.reason },
        command.key,
      );
      retry.current = null;
      if (action === 'PRINT') {
        setAttempts(result.print_attempt ?? count);
        await printReceipt(receiptHtml(result));
      } else {
        onResolved(
          action === 'PRINTED' ? t('Receipt marked as printed.') : t('Sale saved without a printed receipt.'),
        );
      }
    } catch (cause) {
      const problem = cause as RequestError;
      if (problem.status && problem.status < 500) retry.current = null;
      if (problem.code === 'RECEIPT_RESOLVED') {
        onResolved(problem.message);
      } else {
        setError(
          retry.current
            ? t('The register did not receive a reply. Retry the same action to confirm the receipt status.')
            : problem.message,
        );
      }
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  if (!open) return null;
  const blocked = (action: Action) => busy || !online || !!(retry.current && retry.current.action !== action);
  return (
    <Overlay title={t('Receipt {number}', { number: receipt.number })} onClose={() => !busy && onClose()}>
      <div className="pos-sale-done" aria-live="polite">
        <span>{t('Sale saved · receipt not printed')}</span>
        <strong>
          <Money value={receipt.total_amount} />
        </strong>
        <div className="pos-sale-change">
          <span>{t('Change')}</span>
          <strong>
            <Money value={receipt.change_amount} dash={false} />
          </strong>
        </div>
        {count > 0 && (
          <>
            <span>{t('Confirm when the receipt comes out of the printer.')}</span>
            <label>
              {t('Reason if closing without a receipt (optional)')}
              <input
                value={reason}
                maxLength={200}
                onChange={(event) => setReason(event.target.value)}
                disabled={busy || !!retry.current}
              />
            </label>
          </>
        )}
        {error && <p role="alert">{error}</p>}
        <SendReceipt saleId={receipt.id} online={online} />
      </div>
      <div className="dialog-footer">
        <button className="button secondary" type="button" disabled={busy} onClick={onClose}>
          {t('Later')}
        </button>
        <button
          className="button secondary"
          type="button"
          disabled={blocked('NO_RECEIPT')}
          onClick={() => void submit('NO_RECEIPT')}
        >
          {t('No receipt')}
        </button>
        {count > 0 && (
          <button
            className="button secondary"
            type="button"
            disabled={blocked('PRINTED')}
            onClick={() => void submit('PRINTED')}
          >
            {t('It printed')}
          </button>
        )}
        <button
          className="button primary"
          type="button"
          disabled={blocked('PRINT')}
          onClick={() => void submit('PRINT')}
        >
          {count > 0 ? t('Retry print') : t('Print receipt')}
        </button>
      </div>
    </Overlay>
  );
}
