import { useState } from 'react';
import { LoaderCircle, Trash2, WifiOff } from 'lucide-react';
import { useOptionalWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { centsToDecimal, toCents } from '../accounting/cents';
import { posCents } from './money';
import { CARD_BRANDS, checkTenders, lineKey, proposeAmount, quickCash } from './cart';
import type { MethodType, TenderDraft } from './cart';
import type { Quote } from './api';
import type { PayPreset } from './sale';
import { BankTransferTender } from './BankTransferTender';
import type { TransferMethod } from './bankTransfer';
import { LankaQrTender } from '../payments/LankaQrTender';
import { useLocale } from '../i18n/LocaleProvider';

type CheckoutTender = TenderDraft & {
  terminalApproval?: 'manual' | 'demo';
  /** V118: the bank method verifies transfers (its account, hint and suggested reference). */
  transfer?: TransferMethod;
  /** V127: the method shows a LankaQR code, and the cashier confirmed the customer's success screen. */
  qr?: boolean;
  qrPaid?: boolean;
};

/**
 * Split tenders (V84): card, bank/QR, on account and store credit first, one cash line for the rest with change. The
 * check mirrors the server's rules; the server decides (credit limit, dunning hold, store credit, stock) when the sale
 * is completed in one transaction.
 */
export function PayDialog({
  total,
  methods,
  preset,
  named,
  storeCredit,
  pickup,
  online,
  offline = false,
  pending,
  error,
  transferMethods,
  lankaqrSession,
  onPay,
  onClose,
}: {
  total: bigint;
  methods: Row[];
  /** The tender chosen on the sale screen (V90): one method and amount, or 'split' to start empty. */
  preset?: PayPreset;
  named: boolean;
  storeCredit: bigint | null;
  /** `final: false` (V115) is a partial collection: the rest of the reservation stays booked. */
  pickup?: { number: string; advance: bigint; bookedTotal: bigint; lines: Quote['lines']; final?: boolean };
  online: boolean;
  /** V123: an offline sale from this device's pack: cash, or card with the terminal's approval code. */
  offline?: boolean;
  pending: boolean;
  error: string;
  /** V118: the active bank methods that verify transfers (`GET /pos/bank-transfer-methods`). */
  transferMethods?: TransferMethod[];
  /** V127: the open shift for the till's LankaQR code (`GET /pos/lankaqr`); none = no code shown. */
  lankaqrSession?: string;
  onPay: (tenders: TenderDraft[]) => void;
  onClose: () => void;
}) {
  const { t: tr } = useLocale();
  // V123: the offline till opened without a connection has no workspace (and is never a demo tour).
  const demo = useOptionalWorkspace()?.user.tenant.demo === true;
  const draft = (method: Row, amount: string) => tenderDraft(method, amount, transferMethods);
  const [tenders, setTenders] = useState<CheckoutTender[]>(() => {
    if (total <= 0n) return [];
    if (preset === 'split') return [];
    const chosen = preset && methods.find((m) => m.id === preset.methodId);
    if (preset && chosen) return [draft(chosen, preset.amount)];
    const cash = methods.find((m) => m.type === 'CASH');
    return cash && total > 0n ? [draft(cash, centsToDecimal(total))] : [];
  });
  const check = checkTenders(total, tenders, named, storeCredit, tr);
  const paidByAdvance = pickup != null && total === 0n;
  const usable = online || offline;
  const offlineCard = offline && tenders.some((t) => t.type === 'CARD' && !t.approvalCode.trim());
  const problem = paidByAdvance
    ? ''
    : check.problem ||
      (offlineCard ? tr('Type the terminal’s approval code for a card payment taken offline.') : '');
  const unconfirmedCard = tenders.some((t) => t.type === 'CARD' && !t.terminalApproval);
  const unconfirmedQr = tenders.some((t) => t.qr && !t.qrPaid);
  const update = (key: string, changes: Partial<CheckoutTender>) =>
    setTenders((all) =>
      all.map((t) => {
        if (t.key !== key) return t;
        if (changes.amount !== undefined && changes.amount !== t.amount) {
          return {
            ...t,
            ...changes,
            terminalApproval: undefined,
            qrPaid: false,
            ...(t.terminalApproval === 'demo' ? { reference: '', approvalCode: '' } : {}),
          };
        }
        // A new LankaQR reference needs a new confirmation.
        if (changes.reference !== undefined && changes.reference !== t.reference && t.qrPaid)
          return { ...t, ...changes, qrPaid: false };
        return { ...t, ...changes };
      }),
    );
  function add(method: Row) {
    setTenders((all) => {
      // Cash is one line, proposed for what is still due.
      if (method.type === 'CASH')
        return all.some((t) => t.type === 'CASH') ? all : [...all, draft(method, proposeAmount(total, all))];
      const others = all.filter((t) => t.type !== 'CASH');
      const next = [...others, draft(method, proposeAmount(total, others))];
      // A cash line stays last for whatever is still due, and goes when nothing is.
      const cash = all.find((t) => t.type === 'CASH');
      const rest = proposeAmount(total, next);
      return cash && rest ? [...next, { ...cash, amount: rest }] : next;
    });
  }
  const due = check.remaining > 0n ? check.remaining : 0n;
  return (
    <Overlay
      title={pickup ? tr('Collect pickup {number}', { number: pickup.number }) : tr('Payment')}
      onClose={() => !pending && onClose()}
      wide
    >
      <div className="pos-pay-due">
        <span>{pickup ? tr('Balance to pay') : tr('Total to pay')}</span>
        <strong>{posCents(total)}</strong>
      </div>
      {pickup && (
        <div className="pos-form">
          {pickup.final === false && (
            <p role="status">
              {tr('Part collection. The rest of the reservation stays booked for the customer.')}
            </p>
          )}
          {pickup.final !== false && pickup.bookedTotal !== total + pickup.advance && (
            <p role="status">
              {tr('Booked at {booked} · Current total {total}', {
                booked: posCents(pickup.bookedTotal),
                total: posCents(total + pickup.advance),
              })}
            </p>
          )}
          <p>{tr('Advance applied {amount}', { amount: posCents(pickup.advance) })}</p>
          <ul>
            {pickup.lines.map((line) => (
              <li key={text(line.line_no)}>
                {text(line.description)} · {text(line.quantity)} {text(line.unit)}
              </li>
            ))}
          </ul>
        </div>
      )}
      <div className="pos-pay-methods" role="group" aria-label={tr('Add a payment method')}>
        {!paidByAdvance &&
          methods.map((m) => (
            <button
              key={m.id}
              type="button"
              disabled={pending || ((m.type === 'ON_ACCOUNT' || m.type === 'STORE_CREDIT') && !named)}
              title={
                (m.type === 'ON_ACCOUNT' || m.type === 'STORE_CREDIT') && !named
                  ? tr('Choose a named customer first')
                  : undefined
              }
              onClick={() => add(m)}
            >
              {text(m.name)}
            </button>
          ))}
      </div>
      <div className="pos-tenders">
        {tenders.map((t) => (
          <div className="pos-tender" key={t.key}>
            <strong>{t.name}</strong>
            <input
              className="amount"
              inputMode="decimal"
              aria-label={tr('{method} amount', { method: t.name })}
              value={t.amount}
              onChange={(e) => update(t.key, { amount: e.target.value })}
              disabled={pending}
            />
            <button
              type="button"
              className="icon-button"
              aria-label={tr('Remove {item}', { item: t.name })}
              disabled={pending}
              onClick={() => setTenders((all) => all.filter((x) => x.key !== t.key))}
            >
              <Trash2 size={16} />
            </button>
            {t.type === 'CASH' && (
              <div className="pos-quick" role="group" aria-label={tr('Quick cash amounts')}>
                {quickCash(total - check.nonCash > 0n ? total - check.nonCash : 0n).map((c) => (
                  <button
                    key={c.toString()}
                    type="button"
                    disabled={pending}
                    onClick={() => update(t.key, { amount: centsToDecimal(c) })}
                  >
                    {posCents(c)}
                  </button>
                ))}
              </div>
            )}
            {t.type !== 'CASH' && (
              <div className="pos-tender-extra">
                <input
                  aria-label={tr('{method} reference', { method: t.name })}
                  placeholder={t.referenceRequired ? tr('Reference (required)') : tr('Reference')}
                  maxLength={80}
                  value={t.reference}
                  onChange={(e) => update(t.key, { reference: e.target.value })}
                  disabled={pending}
                />
                {t.transfer && lankaqrSession && (
                  <LankaQrTender
                    sessionId={lankaqrSession}
                    methodId={t.methodId}
                    amount={toCents(t.amount) ?? 0n}
                    reference={t.reference}
                    confirmed={!!t.qrPaid}
                    onConfirm={(qrPaid) => update(t.key, { qrPaid })}
                    onActive={(qr) => qr !== !!t.qr && update(t.key, { qr })}
                    disabled={pending}
                  />
                )}
                {t.transfer && (
                  <BankTransferTender
                    amount={toCents(t.amount) ?? 0n}
                    method={t.transfer}
                    onUseSuggestion={
                      t.reference === t.transfer.suggested_reference || pending
                        ? undefined
                        : (reference) => update(t.key, { reference })
                    }
                  />
                )}
                {t.type === 'CARD' && (
                  <>
                    <input
                      aria-label={tr('Card last four digits')}
                      placeholder={tr('Last 4 digits')}
                      inputMode="numeric"
                      maxLength={4}
                      value={t.cardLast4}
                      onChange={(e) => update(t.key, { cardLast4: e.target.value.replace(/\D/g, '') })}
                      disabled={pending}
                    />
                    <input
                      aria-label={tr('Approval code')}
                      placeholder={tr('Approval code')}
                      maxLength={12}
                      value={t.approvalCode}
                      onChange={(e) => update(t.key, { approvalCode: e.target.value })}
                      disabled={pending}
                    />
                    <select
                      aria-label={tr('Card brand')}
                      value={t.cardBrand ?? ''}
                      onChange={(e) => update(t.key, { cardBrand: e.target.value })}
                      disabled={pending}
                    >
                      <option value="">{tr('Card brand')}</option>
                      {CARD_BRANDS.map((brand) => (
                        <option key={brand} value={brand}>
                          {brand === 'LANKAPAY'
                            ? tr('LankaPay')
                            : brand.charAt(0) + brand.slice(1).toLowerCase()}
                        </option>
                      ))}
                    </select>
                    <input
                      aria-label={tr('Terminal ID')}
                      placeholder={tr('Terminal ID')}
                      maxLength={20}
                      value={t.terminalId ?? ''}
                      onChange={(e) => update(t.key, { terminalId: e.target.value })}
                      disabled={pending}
                    />
                    <div className="pos-card-terminal">
                      <label>
                        <input
                          type="checkbox"
                          checked={!!t.terminalApproval}
                          onChange={(event) =>
                            update(
                              t.key,
                              event.target.checked
                                ? { terminalApproval: 'manual' }
                                : {
                                    terminalApproval: undefined,
                                    ...(t.terminalApproval === 'demo'
                                      ? { reference: '', approvalCode: '' }
                                      : {}),
                                  },
                            )
                          }
                          disabled={pending}
                        />
                        {tr('Terminal approved {amount}', { amount: posCents(toCents(t.amount) ?? 0n) })}
                      </label>
                      {demo && (
                        <button
                          type="button"
                          className="button secondary small"
                          disabled={
                            pending ||
                            !usable ||
                            !!t.terminalApproval ||
                            (toCents(t.amount) ?? 0n) <= 0n ||
                            (toCents(t.amount) ?? 0n) > total
                          }
                          onClick={() =>
                            update(t.key, {
                              terminalApproval: 'demo',
                              reference: `DEMO-${newRequestKey().slice(0, 8).toUpperCase()}`,
                              approvalCode: 'DEMO',
                            })
                          }
                        >
                          {tr('Approve on demo terminal')}
                        </button>
                      )}
                      <p>
                        {t.terminalApproval === 'demo'
                          ? tr('Simulated card approval')
                          : tr('Use the card machine first, then confirm the approved amount here.')}
                      </p>
                    </div>
                  </>
                )}
              </div>
            )}
          </div>
        ))}
      </div>
      {storeCredit !== null && named && (
        <p className="pos-muted" style={{ padding: '0 22px' }}>
          {tr('Store credit available: {amount}', { amount: posCents(storeCredit) })}
        </p>
      )}
      <div className="pos-change">
        <span>
          {unconfirmedCard
            ? tr('Awaiting card approval')
            : unconfirmedQr
              ? tr('Awaiting LankaQR payment')
              : check.change > 0n
                ? tr('Change to give')
                : due > 0n
                  ? tr('Still to pay')
                  : tr('Paid in full')}
        </span>
        <strong>{posCents(check.change > 0n ? check.change : due)}</strong>
      </div>
      {offline && (
        <div className="pos-offline" style={{ margin: '0 22px 10px' }}>
          <WifiOff size={16} />{' '}
          {tr(
            'Offline sale: cash, or card on the terminal with its approval code. The receipt prints now and the sale syncs when the network is back.',
          )}
        </div>
      )}
      {!usable && (
        <div className="pos-offline" style={{ margin: '0 22px 10px' }}>
          <WifiOff size={16} />{' '}
          {tr('Offline: the sale cannot be completed until the network is back. The cart is kept.')}
        </div>
      )}
      {(error || (problem && tenders.length > 0)) && (
        <div className="form-error" role="alert" style={{ margin: '0 22px 10px' }}>
          {error || problem}
        </div>
      )}
      <div className="dialog-footer">
        <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
          {tr('Back to the sale')}
        </button>
        <button
          type="button"
          className="button primary"
          disabled={pending || !usable || !!problem || unconfirmedCard || unconfirmedQr}
          onClick={() => onPay(tenders)}
        >
          {pending && <LoaderCircle className="spin" size={15} />}
          {pickup ? tr('Complete collection') : tr('Complete sale')}
        </button>
      </div>
    </Overlay>
  );
}

function tenderDraft(method: Row, amount: string, transferMethods?: TransferMethod[]): CheckoutTender {
  const transfer = transferMethods?.find((item) => item.method_id === method.id);
  return {
    key: lineKey(),
    methodId: method.id,
    type: text(method.type) as MethodType,
    name: text(method.name),
    // A verifying method keeps a required reference (V118).
    referenceRequired: method.reference_required === true || !!transfer,
    amount,
    reference: transfer?.suggested_reference ?? '',
    cardLast4: '',
    approvalCode: '',
    ...(transfer ? { transfer } : {}),
  };
}
