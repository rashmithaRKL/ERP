import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { posMoney } from './money';
import { VOID_REASONS, voidBody, voidRequirement, withApproval } from './controls';
import type { VoidDraft } from './controls';
import { useAsk } from './OverrideDialog';
import { useLocale } from '../i18n/LocaleProvider';

/**
 * V99 void dialog of the till: a quantity reduction, a removed line or the abandoned cart is logged with `POST
 * /pos/voids` before the cart changes. A quick-pick reason logs it in one tap; "Other" takes a typed reason. A void at
 * or above the register's approval amount answers 409 `OVERRIDE_REQUIRED`: a supervisor approves it (`VOID_LINE`,
 * with the subject and amount of the server's 409) and the void is sent again with the approval.
 */
export function VoidDialog({
  draft,
  sessionId,
  cartId,
  registerId,
  amount,
  limit,
  onClose,
  onDone,
}: {
  draft: VoidDraft;
  sessionId: string;
  cartId: string;
  registerId: string;
  /** The value removed (decimal). */
  amount: string;
  /** The register's void approval amount ('' = never). */
  limit: string;
  onClose: () => void;
  onDone: () => void;
}) {
  const { t } = useLocale();
  const key = useRef(newRequestKey());
  const retryKey = useRef(newRequestKey());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [other, setOther] = useState('');
  const { ask, dialog } = useAsk(registerId);
  const reasons = VOID_REASONS[draft.kind];

  async function log(reason: string) {
    if (pending) return;
    setPending(true);
    setError('');
    try {
      const body = voidBody(sessionId, cartId, draft, amount, reason);
      const sent = await withApproval(
        (overrideId) =>
          request(
            '/pos/voids',
            overrideId ? { ...body, overrideId } : body,
            overrideId ? retryKey.current : key.current,
          ),
        voidRequirement(sessionId, cartId, body.lineKey, amount),
        ask,
      );
      if (sent) {
        onDone();
        onClose();
      }
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }

  function submitOther(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void log(other.trim());
  }

  if (dialog) return dialog;
  const title =
    draft.kind === 'CART'
      ? t('Cancel current sale')
      : draft.kind === 'LINE'
        ? t('Remove {item}', { item: draft.line.description })
        : t('Lower {item} to {quantity}', { item: draft.line.description, quantity: draft.quantity });
  const removed = voidBody(sessionId, cartId, draft, amount, '').quantity;
  const what =
    draft.kind === 'CART'
      ? t('Every line removed')
      : t('{quantity} removed', { quantity: [removed, draft.line.unit].filter(Boolean).join(' ') });
  return (
    <Overlay
      title={title}
      subtitle={t('Logged as a void with its reason')}
      focusFirstField={false}
      onClose={() => !pending && onClose()}
    >
      <form onSubmit={submitOther}>
        <div className="pos-form">
          <p className="pos-void-what">
            <span>{what}</span>
            <strong>{posMoney(amount)}</strong>
          </p>
          {limit && (
            <p className="pos-muted">
              {t("Voids of {amount} or more need a supervisor's approval.", { amount: posMoney(limit) })}
            </p>
          )}
          <fieldset className="pos-void-reasons" disabled={pending}>
            <legend>{t('Reason')}</legend>
            <div className="pos-quick">
              {reasons.map((reason, index) => (
                // The reason is logged in English so the back office reads one wording; the button shows it translated.
                <button type="button" key={reason} autoFocus={index === 0} onClick={() => void log(reason)}>
                  {t(reason)}
                </button>
              ))}
            </div>
          </fieldset>
          <label>
            {t('Other reason')}
            <input
              name="reason"
              value={other}
              onChange={(event) => setOther(event.target.value)}
              minLength={3}
              maxLength={200}
              autoComplete="off"
              required
            />
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            {draft.kind === 'CART' ? t('Keep sale') : t('Keep item')}
          </button>
          <button className="button primary" disabled={pending}>
            {pending && <LoaderCircle className="spin" size={15} />}
            {draft.kind === 'CART'
              ? t('Cancel sale')
              : draft.kind === 'LINE'
                ? t('Remove item')
                : t('Lower quantity')}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
