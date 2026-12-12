import { useState } from 'react';
import { LoaderCircle, Trash2, WifiOff } from 'lucide-react';
import { Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { centsToDecimal } from '../accounting/cents';
import { posCents } from './money';
import { checkTenders, lineKey, proposeAmount, quickCash } from './cart';
import type { MethodType, TenderDraft } from './cart';
import type { Quote } from './api';
import type { PayPreset } from './sale';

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
  pending,
  error,
  onPay,
  onClose,
}: {
  total: bigint;
  methods: Row[];
  /** The tender chosen on the sale screen (V90): one method and amount, or 'split' to start empty. */
  preset?: PayPreset;
  named: boolean;
  storeCredit: bigint | null;
  pickup?: { number: string; advance: bigint; bookedTotal: bigint; lines: Quote['lines'] };
  online: boolean;
  pending: boolean;
  error: string;
  onPay: (tenders: TenderDraft[]) => void;
  onClose: () => void;
}) {
  const [tenders, setTenders] = useState<TenderDraft[]>(() => {
    if (total <= 0n) return [];
    if (preset === 'split') return [];
    const chosen = preset && methods.find((m) => m.id === preset.methodId);
    if (preset && chosen) return [draft(chosen, preset.amount)];
    const cash = methods.find((m) => m.type === 'CASH');
    return cash && total > 0n ? [draft(cash, centsToDecimal(total))] : [];
  });
  const check = checkTenders(total, tenders, named, storeCredit);
  const paidByAdvance = pickup != null && total === 0n;
  const problem = paidByAdvance ? '' : check.problem;
  const update = (key: string, changes: Partial<TenderDraft>) =>
    setTenders((all) => all.map((t) => (t.key === key ? { ...t, ...changes } : t)));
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
      title={pickup ? 'Collect pickup ' + pickup.number : 'Payment'}
      onClose={() => !pending && onClose()}
      wide
    >
      <div className="pos-pay-due">
        <span>{pickup ? 'Balance to pay' : 'Total to pay'}</span>
        <strong>{posCents(total)}</strong>
      </div>
      {pickup && (
        <div className="pos-form">
          {pickup.bookedTotal !== total + pickup.advance && (
            <p role="status">
              Booked at {posCents(pickup.bookedTotal)} · Current total {posCents(total + pickup.advance)}
            </p>
          )}
          <p>Advance applied {posCents(pickup.advance)}</p>
          <ul>
            {pickup.lines.map((line) => (
              <li key={text(line.line_no)}>
                {text(line.description)} · {text(line.quantity)} {text(line.unit)}
              </li>
            ))}
          </ul>
        </div>
      )}
      <div className="pos-pay-methods" role="group" aria-label="Add a payment method">
        {!paidByAdvance &&
          methods.map((m) => (
            <button
              key={m.id}
              type="button"
              disabled={pending || ((m.type === 'ON_ACCOUNT' || m.type === 'STORE_CREDIT') && !named)}
              title={
                (m.type === 'ON_ACCOUNT' || m.type === 'STORE_CREDIT') && !named
                  ? 'Choose a named customer first'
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
              aria-label={`${t.name} amount`}
              value={t.amount}
              onChange={(e) => update(t.key, { amount: e.target.value })}
              disabled={pending}
            />
            <button
              type="button"
              className="icon-button"
              aria-label={`Remove ${t.name}`}
              disabled={pending}
              onClick={() => setTenders((all) => all.filter((x) => x.key !== t.key))}
            >
              <Trash2 size={16} />
            </button>
            {t.type === 'CASH' && (
              <div className="pos-quick" role="group" aria-label="Quick cash amounts">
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
                  aria-label={`${t.name} reference`}
                  placeholder={t.referenceRequired ? 'Reference (required)' : 'Reference'}
                  maxLength={80}
                  value={t.reference}
                  onChange={(e) => update(t.key, { reference: e.target.value })}
                  disabled={pending}
                />
                {t.type === 'CARD' && (
                  <>
                    <input
                      aria-label="Card last four digits"
                      placeholder="Last 4 digits"
                      inputMode="numeric"
                      maxLength={4}
                      value={t.cardLast4}
                      onChange={(e) => update(t.key, { cardLast4: e.target.value.replace(/\D/g, '') })}
                      disabled={pending}
                    />
                    <input
                      aria-label="Approval code"
                      placeholder="Approval code"
                      maxLength={12}
                      value={t.approvalCode}
                      onChange={(e) => update(t.key, { approvalCode: e.target.value })}
                      disabled={pending}
                    />
                  </>
                )}
              </div>
            )}
          </div>
        ))}
      </div>
      {storeCredit !== null && named && (
        <p className="pos-muted" style={{ padding: '0 22px' }}>
          Store credit available: {posCents(storeCredit)}
        </p>
      )}
      <div className="pos-change">
        <span>{check.change > 0n ? 'Change to give' : due > 0n ? 'Still to pay' : 'Paid in full'}</span>
        <strong>{posCents(check.change > 0n ? check.change : due)}</strong>
      </div>
      {!online && (
        <div className="pos-offline" style={{ margin: '0 22px 10px' }}>
          <WifiOff size={16} /> Offline: the sale cannot be completed until the network is back. The cart is
          kept.
        </div>
      )}
      {(error || (problem && tenders.length > 0)) && (
        <div className="form-error" role="alert" style={{ margin: '0 22px 10px' }}>
          {error || problem}
        </div>
      )}
      <div className="dialog-footer">
        <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
          Back to the sale
        </button>
        <button
          type="button"
          className="button primary"
          disabled={pending || !online || !!problem}
          onClick={() => onPay(tenders)}
        >
          {pending && <LoaderCircle className="spin" size={15} />}
          {pickup ? 'Complete collection' : 'Complete sale'}
        </button>
      </div>
    </Overlay>
  );
}

function draft(method: Row, amount: string): TenderDraft {
  return {
    key: lineKey(),
    methodId: method.id,
    type: text(method.type) as MethodType,
    name: text(method.name),
    referenceRequired: method.reference_required === true,
    amount,
    reference: '',
    cardLast4: '',
    approvalCode: '',
  };
}
