import { useEffect, useRef } from 'react';
import { centsToDecimal } from '../accounting/cents';
import { posCents } from '../pos/money';
import { useLankaQr } from './api';
import { QrCode } from './QrCode';
import './payments.css';

/**
 * V127 LankaQR at checkout: the shop's code for the amount and the transfer reference, drawn on screen. The customer
 * scans it with their banking app; the cashier confirms the success screen with the reference, and the sale completes
 * with the payment pending verification against the bank statement (as every V118 bank transfer). A static code (no
 * amount) is shown when the workspace uses its bank's printed code.
 */
export function LankaQrTender({
  sessionId,
  methodId,
  amount,
  reference,
  confirmed,
  onConfirm,
  onActive,
  disabled,
}: {
  sessionId: string;
  methodId: string;
  amount: bigint;
  reference: string;
  confirmed: boolean;
  onConfirm: (value: boolean) => void;
  /** Tells the checkout whether this method shows a code (its confirmation is then required). */
  onActive?: (on: boolean) => void;
  disabled?: boolean;
}) {
  const config = useLankaQr(sessionId);
  const on = config.data?.enabled === true && config.data.method_id === methodId;
  const report = useRef(onActive);
  report.current = onActive;
  useEffect(() => report.current?.(on), [on]);
  const ref = reference.trim();
  const code = useLankaQr(
    on && amount > 0n ? sessionId : undefined,
    centsToDecimal(amount),
    ref || undefined,
  );
  if (!on) return null;
  return (
    <div className="pay-lankaqr" role="group" aria-label="LankaQR payment">
      <div className="pay-lankaqr-code">
        {code.data?.payload ? (
          <QrCode value={code.data.payload} size={200} label={`LankaQR code for ${posCents(amount)}`} />
        ) : (
          <p role="status">{code.isError ? code.error.message : 'Preparing the code…'}</p>
        )}
      </div>
      <div className="pay-lankaqr-text">
        <strong>{config.data?.merchant_name}</strong>
        <span>
          {code.data?.dynamic === false
            ? `Static code: the customer types ${posCents(amount)} in their app.`
            : `Scan to pay ${posCents(amount)}.`}
        </span>
        <label className="pay-confirm">
          <input
            type="checkbox"
            checked={confirmed}
            disabled={disabled || !ref}
            onChange={(e) => onConfirm(e.target.checked)}
          />
          Paid: the customer's app shows success{ref ? ` for reference ${ref}` : ''}
        </label>
        <p className="pos-muted">
          The payment stays pending until Finance matches the bank credit. Confirmation from the bank itself
          needs a bank connection your bank provides on request.
        </p>
      </div>
    </div>
  );
}
