import type { ReactNode } from 'react';
import { useState } from 'react';
import {
  Banknote,
  ChevronDown,
  CreditCard,
  LoaderCircle,
  LockKeyhole,
  Minus,
  Plus,
  QrCode,
  ShieldCheck,
  ShoppingCart,
  Split,
  Trash2,
  User,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { text } from '../../lib/format';
import { serverCents } from '../receivables/money';
import { OVERRIDE_LABELS } from './api';
import { markdownLabel } from './markdowns';
import type { Quote } from './api';
import { updateLine } from './cart';
import type { Cart, CartLine, Requirement } from './cart';
import { posCents, posMoney } from './money';
import { quantityCommit } from './controls';
import { cartBaseQuantities, lineShortfall, stockOf } from './catalogBrowse';
import type { Details } from './catalogBrowse';
import { cashChange, initials, stepQuantity, withSaleDiscount } from './sale';
import type { DiscountMode, SaleEstimate, TenderTile, TileKey } from './sale';
import { CartLineSerials, CartSerialFactors } from '../serials/PosSerials';
import { useLocale } from '../i18n/LocaleProvider';

const TILE_ICONS: Record<TileKey, LucideIcon> = {
  CASH: Banknote,
  CARD: CreditCard,
  BANK: QrCode,
  SPLIT: Split,
};

/**
 * The right-hand Current Sale panel of the POS terminal (V90): customer, the cart lines with a quantity stepper, the
 * sale discount as a percentage or an amount, the server-quoted subtotal, tax and total, cash received with change,
 * the register's payment tiles and Review & Pay. Totals come from the live quote; until it arrives (or offline) the
 * panel shows the estimate and says so.
 */
export function CurrentSale({
  cart,
  quote,
  quoting,
  estimate,
  sessionNumber,
  locked,
  online,
  payOffline = false,
  problem,
  missing,
  tiles,
  tile,
  onTile,
  cashReceived,
  onCashReceived,
  onChange,
  onVoid,
  onReduce,
  onCustomer,
  onReview,
  details = new Map(),
  onShift,
  onHelp,
}: {
  cart: Cart;
  /** The server's quote of exactly this cart, or null while it loads, offline or when the cart has a problem. */
  quote: Quote | null;
  quoting: boolean;
  estimate: SaleEstimate;
  sessionNumber: string;
  locked: boolean;
  online: boolean;
  /** V123: offline, this device can take the payment from its offline pack. */
  payOffline?: boolean;
  problem: string;
  /** Approvals the quote asks for that no supervisor has granted yet. */
  missing: Requirement[];
  tiles: TenderTile[];
  tile: TileKey | null;
  onTile: (key: TileKey) => void;
  cashReceived: string;
  onCashReceived: (value: string) => void;
  onChange: (cart: Cart) => void;
  onVoid: (target: CartLine | 'cart') => void;
  /** V99: a committed quantity below the line's quantity, to be logged as a void before the cart changes. */
  onReduce: (line: CartLine, quantity: string) => void;
  onCustomer: () => void;
  onReview: () => void;
  /** Stock of the cart's items (`GET /pos/insights/details`): lines asking for more than can be sold are flagged. */
  details?: Details;
  /** Opens the keyboard shortcut list. */
  onHelp?: () => void;
  onShift?: () => void;
}) {
  const { t } = useLocale();
  const [chosenMode, setMode] = useState<DiscountMode>('PCT');
  // A resumed or restored cart keeps the discount kind it was saved with.
  const mode: DiscountMode = cart.saleDiscountAmount ? 'AMOUNT' : cart.saleDiscountPct ? 'PCT' : chosenMode;
  const [open, setOpen] = useState<string | null>(null);
  // Typed quantities are drafts until Enter or leaving the field, so a mistyped digit is never a reduction.
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const dropDraft = (key: string) =>
    setDrafts((current) => {
      const rest = { ...current };
      delete rest[key];
      return rest;
    });
  function commit(line: CartLine) {
    const typed = drafts[line.key];
    dropDraft(line.key);
    if (typed === undefined) return;
    const next = quantityCommit(line.quantity, typed);
    if (next.kind === 'REMOVE') onVoid(line);
    else if (next.kind === 'REDUCE') onReduce(line, next.quantity);
    else if (next.kind === 'INCREASE') onChange(updateLine(cart, line.key, { quantity: next.quantity }));
  }
  const total = quote ? serverCents(quote.total_amount) : null;
  const shownTotal = total ?? estimate.total;
  const cash = cashChange(total, cashReceived);
  const lines = cart.lines.length;
  const customer =
    cart.customerName ||
    text(quote?.customer?.name) ||
    (cart.customerId ? t('Named customer') : t('Walk-in customer'));
  const discountValue = (mode === 'PCT' ? cart.saleDiscountPct : cart.saleDiscountAmount) ?? '';
  const discount = quote ? serverCents(quote.discount_total) : estimate.discount;
  const canPay = !locked && (online || payOffline) && !problem;
  const payLabel = lines ? t('Review & Pay ({total})', { total: posCents(shownTotal) }) : t('Review & Pay');
  /** A line's stock note: more than can be sold, only expired stock, or low stock. */
  function lineStock(line: CartLine, index: number): { tone: 'out' | 'low'; text: string } | null {
    if (!line.itemId || !details.has(line.itemId)) return null;
    const own = cart.lines
      .filter((other, i) => i < index && other.itemId === line.itemId)
      .reduce((sum, other) => sum + (cartBaseQuantities([other], details).get(line.itemId!) ?? 0), 0);
    const short = lineShortfall(line, details, own);
    const stock = stockOf({ id: line.key, item_id: line.itemId, unit: line.unit }, details);
    if (short !== null) {
      const left = Math.max(0, Number(line.quantity) - short);
      return {
        tone: 'out',
        text:
          stock.state === 'expired' || (stock.sellable ?? 0) <= 0
            ? stock.expired > 0
              ? t('Only expired stock: cannot be sold')
              : t('Out of stock: cannot be sold')
            : t('Only {quantity} {unit} can be sold', {
                quantity: left.toLocaleString('en-LK', { maximumFractionDigits: 3 }),
                unit: line.unit ?? '',
              }).replace(/\s+/g, ' '),
      };
    }
    if (stock.state === 'low') return { tone: 'low', text: t('Low stock') };
    return null;
  }
  return (
    <>
      <section className="pos-sale-cart" aria-label={t('Current sale')}>
        <header className="pos-sale-cart-head">
          <ShoppingCart size={17} aria-hidden="true" />
          <h2>{t('Current Sale')}</h2>
          <span className="pos-sale-bill">
            {cart.parkedId
              ? t('Resumed bill')
              : cart.exchangeReturnId
                ? t('Exchange')
                : t('Session {number}', { number: sessionNumber })}
          </span>
          {onShift && (
            <button type="button" className="text-button pos-shift-link" disabled={locked} onClick={onShift}>
              {t('My shift')}
            </button>
          )}
          {(lines > 0 || cart.exchangeReturnId) && (
            <button
              type="button"
              className="pos-sale-clear"
              disabled={locked || !online}
              onClick={() => onVoid('cart')}
            >
              <Trash2 size={16} aria-hidden="true" /> {t('Clear')}
            </button>
          )}
        </header>
        <div className="pos-sale-customer">
          <button type="button" disabled={locked || !online} onClick={onCustomer} aria-haspopup="dialog">
            <User size={16} aria-hidden="true" />
            <span>
              <span className="sr-only">{t('Customer:')} </span>
              {customer}
            </span>
            <ChevronDown size={16} aria-hidden="true" />
          </button>
        </div>
        <div className="pos-sale-lines-head" aria-hidden="true">
          <span>{t('Item')}</span>
          <span>{t('Qty')}</span>
          <span className="pos-sale-col-price">{t('Price')}</span>
          <span>{t('Amount')}</span>
          <span />
        </div>
        <CartSerialFactors cart={cart} details={details} onChange={onChange} />
        <ul className="pos-sale-lines">
          {!lines && <li className="pos-sale-empty">{t('Scan or tap a product to start the sale.')}</li>}
          {cart.lines.map((line, index) => {
            const expanded = open === line.key || (line.openPrice && !line.unitPrice);
            const amount =
              quote?.lines[index]?.gross_amount != null
                ? serverCents(quote.lines[index].gross_amount)
                : estimate.lines[index];
            const price = line.unitPrice ?? (line.openPrice ? null : line.listPrice);
            const less = stepQuantity(line.quantity, -1);
            const adjusted = line.unitPrice !== null || !!line.discountPct;
            const stockNote = lineStock(line, index);
            const markdown = markdownLabel(quote?.lines[index]);
            return (
              <li className="pos-sale-line" key={line.key}>
                <span className="pos-sale-thumb" aria-hidden="true">
                  {initials(line.description)}
                </span>
                <button
                  type="button"
                  className="pos-sale-line-name"
                  aria-expanded={expanded}
                  aria-controls={`adjust-${line.key}`}
                  onClick={() => setOpen(open === line.key ? null : line.key)}
                >
                  <strong>{line.description}</strong>
                  <small>
                    {line.sku} {line.unit}
                    {adjusted && <em> · {t('adjusted')}</em>}
                    {markdown && <em className="pos-markdown"> · {markdown}</em>}
                  </small>
                  <span className="sr-only">, {t('change price or discount')}</span>
                </button>
                <span className="pos-sale-stepper">
                  <button
                    type="button"
                    aria-label={t('One less {item}', { item: line.description })}
                    disabled={locked || !less || !online}
                    title={online ? undefined : t('Reconnect to lower a quantity')}
                    onClick={() => less && onReduce(line, less)}
                  >
                    <Minus size={16} aria-hidden="true" />
                  </button>
                  <input
                    id={`pos-qty-${index}`}
                    aria-label={t('Quantity for {item}', { item: line.description })}
                    aria-describedby="pos-sale-qty-hint"
                    inputMode="decimal"
                    enterKeyHint="done"
                    value={drafts[line.key] ?? line.quantity}
                    disabled={locked}
                    onChange={(event) => setDrafts({ ...drafts, [line.key]: event.target.value })}
                    onBlur={() => commit(line)}
                    onKeyDown={(event) => {
                      if (event.key === 'Enter') {
                        event.preventDefault();
                        commit(line);
                      } else if (event.key === 'Escape' && drafts[line.key] !== undefined) {
                        event.stopPropagation();
                        dropDraft(line.key);
                      }
                    }}
                  />
                  <button
                    type="button"
                    aria-label={t('One more {item}', { item: line.description })}
                    disabled={locked}
                    onClick={() =>
                      onChange(
                        updateLine(cart, line.key, { quantity: stepQuantity(line.quantity, 1) ?? '1' }),
                      )
                    }
                  >
                    <Plus size={16} aria-hidden="true" />
                  </button>
                </span>
                <span className="pos-sale-col-price pos-sale-num">{price ? posMoney(price) : '—'}</span>
                <span className="pos-sale-num pos-sale-amount">
                  {amount == null ? '—' : posCents(amount)}
                </span>
                <button
                  type="button"
                  className="pos-sale-trash"
                  aria-label={t('Remove {item}', { item: line.description })}
                  disabled={locked || !online}
                  onClick={() => onVoid(line)}
                >
                  <Trash2 size={16} aria-hidden="true" />
                </button>
                {stockNote && (
                  <p className={`pos-till-line-stock ${stockNote.tone}`} role="status">
                    {stockNote.text}
                  </p>
                )}
                <CartLineSerials
                  line={line}
                  disabled={locked}
                  onChange={(serials) => onChange(updateLine(cart, line.key, { serials }))}
                />
                {expanded && (
                  <div className="pos-sale-adjust" id={`adjust-${line.key}`}>
                    <label>
                      {line.openPrice ? t('Unit price') : t('Price override')}
                      <input
                        inputMode="decimal"
                        placeholder={line.listPrice}
                        value={line.unitPrice ?? ''}
                        disabled={locked}
                        onChange={(event) =>
                          onChange(updateLine(cart, line.key, { unitPrice: event.target.value || null }))
                        }
                      />
                    </label>
                    <label>
                      {t('Discount %')}
                      <input
                        inputMode="decimal"
                        value={line.discountPct ?? ''}
                        disabled={locked}
                        onChange={(event) =>
                          onChange(updateLine(cart, line.key, { discountPct: event.target.value || null }))
                        }
                      />
                    </label>
                  </div>
                )}
              </li>
            );
          })}
        </ul>
        {lines > 0 && (
          <p id="pos-sale-qty-hint" className="sr-only">
            {t('Lowering a quantity is logged as a void with a reason.')}
          </p>
        )}
        {lines > 0 && (
          <dl className="pos-sale-sums">
            <dt>{lines === 1 ? t('Subtotal (1 item)') : t('Subtotal ({count} items)', { count: lines })}</dt>
            <dd>{posCents(quote ? serverCents(quote.subtotal) : estimate.subtotal)}</dd>
            <dt className="pos-sale-discount">
              <span id="pos-sale-discount-label">{t('Discount')}</span>
              <span className="pos-sale-toggle" role="group" aria-label={t('Discount as')}>
                <button
                  type="button"
                  aria-pressed={mode === 'PCT'}
                  disabled={locked}
                  onClick={() => {
                    setMode('PCT');
                    if (cart.saleDiscountAmount) onChange(withSaleDiscount(cart, 'PCT', ''));
                  }}
                >
                  %
                </button>
                <button
                  type="button"
                  aria-pressed={mode === 'AMOUNT'}
                  disabled={locked}
                  onClick={() => {
                    setMode('AMOUNT');
                    if (cart.saleDiscountPct) onChange(withSaleDiscount(cart, 'AMOUNT', ''));
                  }}
                >
                  LKR
                </button>
              </span>
            </dt>
            <dd>
              <input
                id="pos-sale-discount-input"
                className="pos-sale-discount-input"
                aria-labelledby="pos-sale-discount-label"
                aria-describedby="pos-sale-discount-amount"
                inputMode="decimal"
                placeholder={mode === 'PCT' ? '0 %' : '0.00'}
                value={discountValue}
                disabled={locked}
                onChange={(event) => onChange(withSaleDiscount(cart, mode, event.target.value))}
              />
              <small id="pos-sale-discount-amount">{discount > 0n ? `−${posCents(discount)}` : ''}</small>
            </dd>
            <dt>{quote?.prices_include_tax ? t('Tax (included)') : t('Tax')}</dt>
            <dd>{quote ? posMoney(quote.tax_amount) : quoting ? '…' : '—'}</dd>
          </dl>
        )}
        {lines > 0 && problem && (
          <p className="pos-sale-notice" role="status">
            {problem}
          </p>
        )}
      </section>
      <div className="pos-sale-pay">
        <div className="pos-sale-total" aria-live="polite" aria-atomic="true">
          <span>
            {t('Total')}
            {lines > 0 && !quote && <small>{quoting ? t('Pricing…') : t('Estimate · tax on review')}</small>}
          </span>
          <strong>{posCents(shownTotal)}</strong>
        </div>
        {tile === 'CASH' && lines > 0 && (
          <>
            <label className="pos-sale-cash">
              <span>{t('Cash received')}</span>
              <input
                inputMode="decimal"
                autoComplete="off"
                placeholder="0.00"
                value={cashReceived}
                disabled={locked}
                onChange={(event) => onCashReceived(event.target.value)}
              />
            </label>
            {cash.received !== null && (
              <div
                className={cash.short !== null ? 'pos-sale-change short' : 'pos-sale-change'}
                aria-live="polite"
                aria-atomic="true"
              >
                <span>{cash.short !== null ? t('Short') : t('Change')}</span>
                <strong>
                  {cash.short !== null
                    ? posCents(cash.short)
                    : cash.change !== null
                      ? posCents(cash.change)
                      : '…'}
                </strong>
              </div>
            )}
          </>
        )}
        {missing.length > 0 && (
          <p className="pos-sale-approval" role="status">
            <ShieldCheck size={16} aria-hidden="true" />
            {t('Supervisor approval needed: {actions}', {
              actions: [
                ...new Set(
                  missing.map((r) => (OVERRIDE_LABELS[r.action] ? t(OVERRIDE_LABELS[r.action]) : r.action)),
                ),
              ].join(', '),
            })}
          </p>
        )}
        <PaymentTiles tiles={tiles} tile={tile} locked={locked} onTile={onTile} />
        <button
          type="button"
          className="button primary pos-sale-review"
          disabled={!canPay}
          aria-keyshortcuts="F4"
          onClick={onReview}
        >
          {locked ? (
            <LoaderCircle className="spin" size={17} aria-hidden="true" />
          ) : (
            <ShoppingCart size={17} aria-hidden="true" />
          )}
          {payLabel}
        </button>
        <p className="pos-sale-keys">
          <kbd>F2</kbd> {t('search')} · <kbd>F3</kbd> {t('qty')} · <kbd>F4</kbd> {t('pay')} · <kbd>F7</kbd>{' '}
          {t('discount')} · <kbd>F8</kbd> {t('park')} · <kbd>F9</kbd> {t('customer')}{' '}
          {onHelp && (
            <button type="button" className="pos-till-help" aria-keyshortcuts="F1" onClick={onHelp}>
              {t('All keys (F1)')}
            </button>
          )}
        </p>
      </div>
      {lines > 0 && (
        <div className="pos-sale-mobilebar">
          <span>
            {lines === 1 ? t('1 item') : t('{count} items', { count: lines })}
            <strong>{posCents(shownTotal)}</strong>
          </span>
          <button
            type="button"
            className="button primary pos-sale-review"
            disabled={!canPay}
            onClick={onReview}
          >
            <ShoppingCart size={16} aria-hidden="true" /> {t('Review & Pay')}
          </button>
        </div>
      )}
    </>
  );
}

function PaymentTiles({
  tiles,
  tile = null,
  locked = true,
  onTile,
}: {
  tiles: TenderTile[];
  tile?: TileKey | null;
  locked?: boolean;
  onTile?: (key: TileKey) => void;
}) {
  const { t } = useLocale();
  return (
    tiles.length > 0 && (
      <div className="pos-sale-tiles" role="radiogroup" aria-label={t('Payment method')}>
        {tiles.map((option) => {
          const Icon = TILE_ICONS[option.key];
          return (
            <button
              type="button"
              role="radio"
              aria-checked={tile === option.key}
              key={option.key}
              disabled={locked || !onTile}
              onClick={onTile ? () => onTile(option.key) : undefined}
            >
              <Icon size={17} aria-hidden="true" />
              {t(option.label)}
            </button>
          );
        })}
      </div>
    )
  );
}

// No saved cart, customer details or live checkout callbacks cross the shift boundary.
export function StandbySale({
  tiles,
  title,
  message,
  children,
}: {
  tiles: TenderTile[];
  title: string;
  message: string;
  children: ReactNode;
}) {
  const { t } = useLocale();
  return (
    <>
      <section className="pos-sale-cart" aria-label={t('Current sale')}>
        <header className="pos-sale-cart-head">
          <ShoppingCart size={17} aria-hidden="true" />
          <h2>{t('Current Sale')}</h2>
          <span className="pos-sale-bill">{t('Browse only')}</span>
        </header>
        <div className="pos-shift-message">
          <LockKeyhole size={22} aria-hidden="true" />
          <div role="status">
            <strong>{title}</strong>
            <p>{message}</p>
          </div>
          {children}
        </div>
      </section>
      <div className="pos-sale-pay">
        <div className="pos-sale-total">
          <span>{t('Total')}</span>
          <strong>—</strong>
        </div>
        <PaymentTiles tiles={tiles} />
        <button className="button primary pos-sale-review" type="button" disabled>
          <ShoppingCart size={17} aria-hidden="true" />
          {t('Review & Pay')}
        </button>
      </div>
    </>
  );
}
