import { useDeferredValue, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { RotateCcw } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { centsToDecimal, toCents } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { printReceipt } from './printer/printing';
import { POS, qs, usePosRefresh } from './api';
import type { Receipt, ReturnReceipt } from './api';
import { lineKey, validQuantity } from './cart';
import type { Approval, Requirement } from './cart';
import { pendingReturnApproval, quoteBody, submitReturn } from './controls';
import type { Ask, ReturnQuote } from './controls';
import { OverrideDialog, useAsk } from './OverrideDialog';
import { returnReceiptHtml } from './receipt';
import { Money, PosDialog, opt, str } from './shared';
import { lineSerialProps, ReturnLineSerials, returnSerials } from '../serials/PosSerials';
import { useLocale } from '../i18n/LocaleProvider';

type ReturnLine = {
  saleLineId?: string;
  /** V112: the returned units of a serial-tracked item. */
  serials?: string[];
  itemId?: string;
  chargeCode?: string;
  unit?: string;
  unitPrice?: string | null;
  quantity: string;
  restock?: string | null;
};
type ReturnDraft = { sessionId: string; saleId?: string; reason: string; lines: ReturnLine[] };

export function ReturnSale({
  sessionId,
  registerId,
  methods,
  embedded,
  receiptNumber,
  onClose,
  onExchange,
}: {
  sessionId: string;
  registerId: string;
  methods: Row[];
  embedded?: boolean;
  receiptNumber?: string;
  onClose: () => void;
  onExchange?: (id: string, customerId: string | null, customerName: string) => void;
}) {
  const { t } = useLocale();
  const refresh = usePosRefresh();
  const [receipt, setReceipt] = useState<Receipt | null>(null);
  const [withoutReceipt, setWithoutReceipt] = useState(false);
  const [draft, setDraft] = useState<{ body: ReturnDraft; quote: ReturnQuote } | null>(null);
  const [approval, setApproval] = useState<Approval | null>(null);
  const [tenderApproval, setTenderApproval] = useState<Approval | null>(null);
  const [finished, setFinished] = useState<ReturnReceipt | null>(null);
  const [voiding, setVoiding] = useState(false);
  const [approvalRequest, setApprovalRequest] = useState<Requirement | null>(null);
  const tenderAsk = useAsk(registerId);
  // A granted cash approval is kept, so a refund refused for another reason is retried without asking again.
  const askTender: Ask = async (requirement) => {
    const granted = await tenderAsk.ask(requirement);
    if (granted) setTenderApproval(granted);
    return granted;
  };
  const [selected, setSelected] = useState<{ key: string; product: Row }[]>([]);
  const [search, setSearch] = useState('');
  const q = useDeferredValue(search.trim());
  const products = useQuery({
    queryKey: [POS, 'return-catalog', registerId, q],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/pos/catalog' + qs({ registerId, q }), undefined, undefined, { signal }),
    enabled: withoutReceipt && !draft && q.length > 0,
  });

  function done(result: ReturnReceipt) {
    setFinished(result);
    void refresh();
  }

  if (finished)
    return (
      <Overlay title={t('Return {number}', { number: text(finished.return.number) })} onClose={onClose}>
        <div className="pos-form">
          <p className="pos-done" role="status">
            <span>{finished.return.kind === 'RETURN' ? t('Refund recorded') : t('Receipt voided')}</span>
            <strong>
              <Money value={finished.return.total_amount} />
            </strong>
          </p>
        </div>
        <div className="dialog-footer">
          <button className="button secondary" onClick={onClose}>
            {t('Done')}
          </button>
          <button className="button secondary" onClick={() => printReceipt(returnReceiptHtml(finished))}>
            {t('Print return receipt')}
          </button>
          {finished.return.kind === 'RETURN' && onExchange && (
            <button
              className="button primary"
              onClick={() => {
                onExchange(
                  text(finished.return.id),
                  text(receipt?.sale.customer_id) || null,
                  text(receipt?.sale.customer_name),
                );
                onClose();
              }}
            >
              {t('Start exchange')}
            </button>
          )}
        </div>
      </Overlay>
    );

  if (approvalRequest)
    return (
      <OverrideDialog
        registerId={registerId}
        requirement={approvalRequest}
        onClose={() => setApprovalRequest(null)}
        onGranted={setApproval}
      />
    );

  if (voiding && receipt) {
    if (approval)
      return (
        <PosDialog
          title={t('Void {number}', { number: text(receipt.sale.number) })}
          submit={t('Void receipt')}
          onClose={() => {
            setVoiding(false);
            setApproval(null);
          }}
          closeOnSuccess={false}
          run={async (form, key) =>
            done(
              await request<ReturnReceipt>(
                `/pos/sales/${encodeURIComponent(text(receipt.sale.id))}/void`,
                { sessionId, reason: str(form, 'reason'), overrideId: approval.id },
                key,
              ),
            )
          }
        >
          <label>
            {t('Reason')} <input name="reason" minLength={3} maxLength={200} required />
          </label>
        </PosDialog>
      );
    return (
      <Overlay title={t('Void receipt')} onClose={() => setVoiding(false)}>
        <div className="pos-form">
          <p>{t('Voiding reverses the full receipt and refunds the original payment methods.')}</p>
          <button
            className="button primary"
            onClick={() =>
              setApprovalRequest({
                action: 'VOID_SALE',
                subject: text(receipt.sale.number),
                amount: receipt.sale.total_amount,
                reason: t('Void the complete receipt'),
              })
            }
          >
            {t('Request manager approval')}
          </button>
        </div>
      </Overlay>
    );
  }

  if (draft) {
    const total = serverCents(draft.quote.total_amount);
    const allowedMethods = new Map(
      methods
        .filter(
          (method) =>
            method.type === 'CASH' || (method.type === 'STORE_CREDIT' && !!receipt?.sale.customer_id),
        )
        .map((method) => [method.id, text(method.name)]),
    );
    for (const tender of receipt?.tenders ?? [])
      allowedMethods.set(text(tender.method_id), text(tender.name));
    const cashRefundable = draft.quote.cash_refundable;
    const closeDraft = () => {
      setDraft(null);
      setApproval(null);
      setTenderApproval(null);
    };
    const needed = pendingReturnApproval(draft.quote, approval);
    if (needed)
      return (
        <Overlay title={t('Manager approval required')} onClose={closeDraft}>
          <div className="pos-form">
            <p>
              {text(needed.reason) || t('Refund approval')} · <Money value={draft.quote.total_amount} />
            </p>
            {cashRefundable != null && (
              <p className="pos-muted">
                {t('Cash refundable on this receipt:')} <Money value={cashRefundable} />
              </p>
            )}
            <button className="button primary" autoFocus onClick={() => setApprovalRequest(needed)}>
              {t('Request manager approval')}
            </button>
          </div>
        </Overlay>
      );
    return (
      <>
        <PosDialog
          title={t('Refund payment')}
          submit={t('Record refund')}
          onClose={closeDraft}
          closeOnSuccess={false}
          disabled={!allowedMethods.size || total <= 0n}
          run={async (form, key) => {
            const refunds = [...allowedMethods.keys()].flatMap((methodId) => {
              const amount = str(form, methodId);
              const cents = amount ? toCents(amount) : 0n;
              if (cents === null || cents < 0n) throw new Error(t('Enter a valid refund amount.'));
              return cents > 0n
                ? [{ methodId, amount: centsToDecimal(cents), reference: opt(form, methodId + '-reference') }]
                : [];
            });
            if (refunds.reduce((sum, refund) => sum + serverCents(refund.amount), 0n) !== total)
              throw new Error(t('The refund amounts must add up to the return total.'));
            const sent = await submitReturn({
              draft: draft.body,
              refunds,
              approval,
              tenderApproval,
              quote: (body) => request<ReturnQuote>('/pos/returns/quote', body),
              post: (body) => request<ReturnReceipt>('/pos/returns', body, key),
              ask: askTender,
            });
            if (sent) done(sent.result);
          }}
        >
          <strong>
            {t('Total refund')} · <Money value={draft.quote.total_amount} />
          </strong>
          {cashRefundable != null && (
            <p className="pos-muted">
              {t('Cash refundable')} · <Money value={cashRefundable} dash={false} />
              {tenderApproval
                ? ` · ${t('approved above this')}`
                : ` (${t('the cash the sale kept, less cash already refunded')}). ${t('More cash needs a supervisor.')}`}
            </p>
          )}
          {[...allowedMethods.entries()].map(([id, name]) => (
            <div className="pos-row" key={id}>
              <label>
                {t('{method} amount', { method: name })}{' '}
                <input
                  name={id}
                  type="number"
                  step="0.01"
                  min="0"
                  defaultValue={allowedMethods.size === 1 ? centsToDecimal(total) : ''}
                />
              </label>
              <label>
                {t('{method} reference', { method: name })} <input name={id + '-reference'} maxLength={80} />
              </label>
            </div>
          ))}
        </PosDialog>
        {tenderAsk.dialog}
      </>
    );
  }

  if (!receipt && !withoutReceipt)
    return (
      <PosDialog
        title={t('Returns')}
        embedded={embedded}
        subtitle={t("Scan or type the number on the customer's receipt, or return without one.")}
        submit={t('Find receipt')}
        onClose={onClose}
        closeOnSuccess={false}
        run={async (form) =>
          setReceipt(await request<Receipt>('/pos/lookup' + qs({ number: str(form, 'number') })))
        }
      >
        <label>
          {t('Receipt number')}{' '}
          <input
            name="number"
            className="pos-receipt-input"
            defaultValue={receiptNumber}
            autoComplete="off"
            spellCheck={false}
            required
          />
        </label>
        <button type="button" className="button secondary" onClick={() => setWithoutReceipt(true)}>
          <RotateCcw size={16} aria-hidden="true" />
          {t('Return without receipt')}
        </button>
      </PosDialog>
    );

  const lines = receipt?.lines.filter((line) => !!validQuantity(text(line.returnable))) ?? [];
  const completed = receipt?.sale.status === 'COMPLETED';
  return (
    <PosDialog
      title={
        receipt ? t('Return {number}', { number: text(receipt.sale.number) }) : t('Return without receipt')
      }
      embedded={embedded}
      submit={t('Review refund')}
      wide
      onClose={onClose}
      closeOnSuccess={false}
      disabled={receipt ? !completed || lines.length === 0 : selected.length === 0}
      run={async (form) => {
        const returnLines: ReturnLine[] = receipt
          ? lines.flatMap((line) => {
              const id = text(line.id);
              const quantity = str(form, id);
              return validQuantity(quantity)
                ? [
                    {
                      saleLineId: id,
                      quantity,
                      restock: opt(form, id + '-restock'),
                      ...returnSerials(
                        form,
                        id + '-serials',
                        quantity,
                        text(line.description),
                        lineSerialProps(line).factor,
                      ),
                    },
                  ]
                : [];
            })
          : selected.map(({ key, product }) => ({
              itemId: text(product.item_id) || undefined,
              chargeCode: text(product.charge_code) || undefined,
              unit: text(product.unit) || undefined,
              quantity: str(form, key),
              unitPrice: opt(form, key + '-price'),
              ...returnSerials(form, key + '-serials', str(form, key), text(product.name)),
            }));
        if (!returnLines.length) throw new Error(t('Enter a quantity to return.'));
        const body = {
          sessionId,
          saleId: text(receipt?.sale.id) || undefined,
          reason: str(form, 'reason'),
          lines: returnLines,
        };
        const quote = await request<ReturnQuote>('/pos/returns/quote', quoteBody(body));
        setDraft({ body, quote });
      }}
    >
      {receipt ? (
        <>
          <div className="pos-order-meta">
            <span>{text(receipt.sale.business_date)}</span>
            {receipt.sale.customer_name && <span>{text(receipt.sale.customer_name)}</span>}
            <span>
              {t('Receipt total')} <Money value={receipt.sale.total_amount} />
            </span>
          </div>
          {!completed && <p>{t('This receipt has been voided.')}</p>}
          {completed && !lines.length && <p>{t('All items on this receipt have been returned.')}</p>}
          {completed &&
            lines.map((line) => (
              <div className="pos-return-line" key={text(line.id)}>
                <span>
                  {text(line.description)}
                  <small>
                    {t('{quantity} available', { quantity: `${text(line.returnable)} ${text(line.unit)}` })}
                  </small>
                </span>
                <input
                  aria-label={t('Return quantity for {item}', { item: text(line.description) })}
                  name={text(line.id)}
                  type="number"
                  min="0"
                  max={text(line.returnable)}
                  step="0.000001"
                />
                {line.kind === 'ITEM' && (
                  <select
                    aria-label={t('Stock destination for {item}', { item: text(line.description) })}
                    name={text(line.id) + '-restock'}
                  >
                    <option value="ORIGINAL_LOT">{t('Original stock')}</option>
                    <option value="QUARANTINE">{t('Quarantine')}</option>
                  </select>
                )}
                <ReturnLineSerials
                  name={text(line.id) + '-serials'}
                  quantityName={text(line.id)}
                  itemId={text(line.item_id)}
                  description={text(line.description)}
                  {...lineSerialProps(line)}
                />
              </div>
            ))}
          {completed && receipt.sale.session_id === sessionId && receipt.returns.length === 0 && (
            <button type="button" className="button secondary" onClick={() => setVoiding(true)}>
              {t('Void full receipt')}
            </button>
          )}
        </>
      ) : (
        <>
          <label>
            {t('Find priced items')}{' '}
            <input value={search} onChange={(event) => setSearch(event.target.value)} />
          </label>
          {products.isError && <p role="alert">{products.error.message}</p>}
          {q && (
            <div className="pos-results">
              {products.data?.items.map((product) => (
                <button
                  type="button"
                  className="pos-result"
                  key={`${product.item_id ?? product.charge_code}:${product.unit}`}
                  onClick={() => {
                    setSelected([...selected, { key: lineKey(), product }]);
                    setSearch('');
                  }}
                >
                  {text(product.name)} · {text(product.sku || product.charge_code)}
                </button>
              ))}
            </div>
          )}
          {selected.map(({ key, product }) => (
            <div className="pos-order" key={key}>
              <strong>{text(product.name)}</strong>
              <div className="pos-row">
                <label>
                  {t('Quantity')}{' '}
                  <input name={key} type="number" min="0.000001" step="0.000001" defaultValue="1" required />
                </label>
                <ReturnLineSerials
                  name={key + '-serials'}
                  quantityName={key}
                  itemId={text(product.item_id)}
                  description={text(product.name)}
                  {...lineSerialProps(product, false)}
                />
                <label>
                  {t('Refund unit price')}{' '}
                  <input
                    name={key + '-price'}
                    type="number"
                    min="0"
                    step="0.01"
                    placeholder={text(product.unit_price)}
                  />
                </label>
              </div>
              <button
                type="button"
                className="button secondary small"
                onClick={() => setSelected(selected.filter((entry) => entry.key !== key))}
              >
                {t('Remove item')}
              </button>
            </div>
          ))}
          <p className="pos-muted">{t('Returned stock without a receipt goes to quarantine.')}</p>
        </>
      )}
      <label>
        {t('Reason')} <input name="reason" minLength={3} maxLength={200} required />
      </label>
    </PosDialog>
  );
}
