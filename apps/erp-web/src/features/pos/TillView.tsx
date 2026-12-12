import { useDeferredValue, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Search, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { printHtml } from '../receivables/statement';
import { POS, lastRegister, qs, rememberRegister, usePosRefresh } from './api';
import type { Quote, Receipt, SessionReport, Till } from './api';
import {
  addToCart,
  cartBody,
  cartProblem,
  emptyCart,
  fromMicros,
  keepApprovals,
  missingApprovals,
  removeLine,
  tenderBody,
  updateLine,
  validQuantity,
} from './cart';
import type { Cart, CartLine, Entry, Requirement, TenderDraft } from './cart';
import {
  clearPending,
  clearTill,
  loadTill,
  saveCart,
  savePending,
  tillKey,
  uncertain,
  useOnline,
} from './offline';
import type { PendingCompletion } from './offline';
import { OverrideDialog } from './OverrideDialog';
import { PayDialog } from './PayDialog';
import { BookPickup, PickupOrders } from './PickupOrders';
import type { SavedPickup } from './PickupOrders';
import { SessionReportView } from './PosHistory';
import { receiptHtml } from './receipt';
import { ReturnSale } from './ReturnSale';
import { Money, PosDialog, ReasonDialog, str } from './shared';
import { CashMovement, CloseSession, ParkedSales } from './TillActions';

export default function TillView() {
  const { user } = useWorkspace();
  const [registerId, selectRegister] = useState(() => lastRegister(user.tenant.id, user.id));
  const till = useQuery({
    queryKey: [POS, 'till', registerId],
    queryFn: async ({ signal }) => {
      const options = { signal };
      const available = await request<Till>('/pos/till', undefined, undefined, options);
      if (
        registerId &&
        available.registers.some((register) => register.id === registerId) &&
        available.register?.id !== registerId
      )
        return request<Till>('/pos/till' + qs({ registerId }), undefined, undefined, options);
      return available;
    },
  });
  if (till.isError && !till.data) return <Empty title="Could not load the till" body={till.error.message} />;
  if (!till.data) return <p role="status">Loading registers…</p>;
  if (!till.data.register)
    return (
      <Empty
        title="No registers available"
        body="Ask a POS manager to set up a register or assign you to one."
      />
    );
  const id = till.data.register.id;
  return (
    <TillRegister
      key={id}
      till={till.data}
      registerId={id}
      changeRegister={(next) => {
        rememberRegister(user.tenant.id, user.id, next);
        selectRegister(next);
      }}
    />
  );
}

function toEntry(row: Row): Entry {
  return {
    itemId: text(row.item_id) || null,
    chargeCode: text(row.charge_code) || null,
    unit: text(row.unit) || null,
    description: text(row.name || row.label),
    sku: text(row.sku || row.charge_code),
    unitPrice: row.unit_price,
    openPrice: row.open_price === true,
    minPrice: row.min_price,
    maxPrice: row.max_price,
  };
}

function TillRegister({
  till,
  registerId,
  changeRegister,
}: {
  till: Till;
  registerId: string;
  changeRegister: (id: string) => void;
}) {
  const { user, notify } = useWorkspace();
  const refresh = usePosRefresh();
  const online = useOnline();
  const storageKey = tillKey(user.tenant.id, user.id, registerId);
  const [saved] = useState(() => loadTill(storageKey));
  const [cart, setCart] = useState(saved.cart);
  const [pending, setPending] = useState(saved.pending);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const [searchCustomers, setSearchCustomers] = useState(false);
  const [customerQuery, setCustomerQuery] = useState('');
  const [dialog, setDialog] = useState<
    'open' | 'close' | 'parked' | 'cash' | 'return' | 'book' | 'pickups' | null
  >(null);
  const [quote, setQuote] = useState<Quote | null>(null);
  const [collecting, setCollecting] = useState<SavedPickup | null>(null);
  const [paying, setPaying] = useState(false);
  const [approval, setApproval] = useState<Requirement | null>(null);
  const [receipt, setReceipt] = useState<Receipt | null>(null);
  const [voidDraft, setVoidDraft] = useState<CartLine | 'cart' | null>(null);
  const [xReport, setXReport] = useState(false);
  const [parkNow, setParkNow] = useState(false);
  const searchInput = useRef<HTMLInputElement>(null);
  // F2 search, F4 pay, F8 park, Esc clears the search: one window listener calling the latest handler.
  const shortcuts = useRef<(event: KeyboardEvent) => void>(() => undefined);
  useEffect(() => {
    const listener = (event: KeyboardEvent) => shortcuts.current(event);
    window.addEventListener('keydown', listener);
    return () => window.removeEventListener('keydown', listener);
  }, []);
  const sessionId = text(till.session?.id);
  const maySell = !!sessionId && till.session_is_mine === true;
  const locked = busy || !!pending;
  const quotePath = `/pos/registers/${encodeURIComponent(registerId)}/quote`;
  const deferredQuery = useDeferredValue(query.trim());
  const deferredCustomer = useDeferredValue(customerQuery.trim());
  const catalog = useQuery({
    queryKey: [POS, 'catalog', registerId, deferredQuery],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/pos/catalog' + qs({ registerId, q: deferredQuery }), undefined, undefined, {
        signal,
      }),
    enabled: online && maySell,
  });
  const customers = useQuery({
    queryKey: [POS, 'customers', deferredCustomer],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/pos/customers' + qs({ q: deferredCustomer }), undefined, undefined, {
        signal,
      }),
    enabled: online && searchCustomers,
  });

  function change(next: Cart) {
    setCart(next);
    saveCart(storageKey, next);
    setQuote(null);
    setError('');
  }

  async function scan(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const code = query.trim();
    if (locked || !online || !code) return;
    setBusy(true);
    setError('');
    try {
      const found = await request<Row>('/pos/scan' + qs({ registerId, code }));
      change(addToCart(cart, toEntry(found), text(found.quantity ?? 1)));
      setQuery('');
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function reviewPayment() {
    if (locked || !online || !maySell || cartProblem(cart)) return;
    setBusy(true);
    setError('');
    try {
      const priced = await request<Quote>(quotePath, cartBody(cart));
      const validApprovals = keepApprovals(priced.overrides, cart.approvals);
      const next = { ...cart, approvals: validApprovals };
      setCart(next);
      saveCart(storageKey, next);
      setQuote(priced);
      const [first] = missingApprovals(priced.overrides, validApprovals);
      if (first) setApproval(first);
      else setPaying(true);
    } catch (err) {
      setQuote(null);
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function bookPickup() {
    if (locked || !online || !maySell || !cart.customerId || cartProblem(cart)) return;
    setBusy(true);
    setError('');
    try {
      const priced = await request<Quote>(quotePath, cartBody(cart));
      if (priced.overrides.length) {
        setError('Remove price overrides or discounts that require supervisor approval before booking.');
        return;
      }
      setQuote(priced);
      setDialog('book');
    } catch (problem) {
      setError((problem as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function reviewPickup(pickupId: string) {
    const pickup = await request<SavedPickup>(
      `/pos/pickups/${encodeURIComponent(pickupId)}` + qs({ registerId }),
    );
    const priced = await request<Quote>(quotePath + qs({ pickupId }), pickup.cart);
    setCollecting(pickup);
    setQuote(priced);
    setDialog(null);
    setPaying(true);
  }

  async function complete(attempt: PendingCompletion) {
    if (busy || !online) return;
    setBusy(true);
    setError('');
    setPending(attempt);
    savePending(storageKey, cart, attempt);
    try {
      const result = await request<Receipt>('/pos/sales', attempt.body, attempt.key);
      clearTill(storageKey);
      setPending(null);
      setCart(emptyCart());
      setQuote(null);
      setCollecting(null);
      setPaying(false);
      setReceipt(result);
      void refresh();
    } catch (err) {
      if (uncertain(err)) {
        setPaying(false);
        setError('The sale may have been recorded. Retry to get its result before ringing up another sale.');
      } else {
        clearPending(storageKey);
        setPending(null);
        setPaying(false);
        setQuote(null);
        setCollecting(null);
        const next = { ...cart, approvals: [] };
        setCart(next);
        saveCart(storageKey, next);
        setError((err as Error).message);
      }
    } finally {
      setBusy(false);
    }
  }

  const problem = cartProblem(cart);
  const idle = !dialog && !paying && !approval && !voidDraft && !searchCustomers && !receipt && !xReport;
  useEffect(() => {
    shortcuts.current = keyboard;
  });
  const keyboard = (event: KeyboardEvent) => {
    if (!idle || !maySell) return;
    if (event.key === 'F2') {
      event.preventDefault();
      searchInput.current?.focus();
      searchInput.current?.select();
    } else if (event.key === 'F4') {
      event.preventDefault();
      void reviewPayment();
    } else if (event.key === 'F8') {
      event.preventDefault();
      if (!locked && online) {
        setParkNow(cart.lines.length > 0 && !cartProblem(cart) && !cart.parkedId);
        setDialog('parked');
      }
    } else if (event.key === 'Escape' && query) {
      event.preventDefault();
      setQuery('');
    }
  };
  return (
    <>
      {!online && (
        <p className="pos-offline" role="status">
          Offline. Your cart is saved on this device. Reconnect to take payment.
        </p>
      )}
      <div className="pos-bar">
        <label>
          Register{' '}
          <select value={registerId} disabled={locked} onChange={(e) => changeRegister(e.target.value)}>
            {till.registers.map((register) => (
              <option key={register.id} value={register.id}>
                {text(register.name)}
              </option>
            ))}
          </select>
        </label>
        {till.session && (
          <span className="pos-session">
            <strong>{text(till.session.number)}</strong>
            {text(till.session.cashier)}
          </span>
        )}
        <span className="pos-spacer" />
        {!till.session && (
          <button className="button primary" disabled={locked || !online} onClick={() => setDialog('open')}>
            Open session
          </button>
        )}
        {maySell && (
          <button className="button secondary" disabled={locked || !online} onClick={() => setDialog('cash')}>
            Drawer activity
          </button>
        )}
        {maySell && (
          <button className="button secondary" disabled={!online} onClick={() => setXReport(true)}>
            X report
          </button>
        )}
        {maySell && (
          <button
            className="button secondary"
            disabled={locked || !online}
            onClick={() => setDialog('return')}
          >
            Return or void
          </button>
        )}
        {maySell && (
          <button
            type="button"
            className="button secondary"
            onClick={() => setDialog('close')}
            disabled={locked || !online || cart.lines.length > 0}
          >
            Close session
          </button>
        )}
      </div>
      {pending && !paying && (
        <div className="pos-pending" role="status">
          <strong>Payment awaiting confirmation</strong>
          <Money value={pending.total} />
          <button
            className="button primary"
            disabled={!online || busy}
            onClick={() => void complete(pending)}
          >
            Check payment
          </button>
        </div>
      )}
      {error && !paying && (
        <p className="pos-notice error" role="alert">
          {error}
        </p>
      )}
      {dialog === 'open' && (
        <PosDialog
          title="Open register session"
          submit="Open session"
          disabled={!online}
          onClose={() => setDialog(null)}
          run={async (form, key) => {
            await request('/pos/sessions', { registerId, openingFloat: str(form, 'openingFloat') }, key);
            await refresh();
          }}
        >
          <label>
            Opening cash{' '}
            <input name="openingFloat" type="number" min="0" step="0.01" defaultValue="0" required />
          </label>
        </PosDialog>
      )}
      {!pending && !till.session && (
        <Empty
          title="No open session"
          body="Open the register with its starting cash amount to begin selling."
        />
      )}
      {!pending && till.session && !maySell && (
        <Empty
          title="Register in use"
          body="Choose another register or ask the current cashier to close this session."
        />
      )}
      {maySell && (
        <div className="pos-till">
          <section className="pos-pane" aria-label="Products">
            <header>
              <h3>Products</h3>
            </header>
            <div className="pos-pane-body">
              <form className="pos-search" onSubmit={scan}>
                <Search size={16} aria-hidden="true" />
                <input
                  ref={searchInput}
                  className="pos-input"
                  aria-label="Search products or scan a barcode"
                  aria-keyshortcuts="F2"
                  placeholder="Search products or scan a barcode (F2)"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  disabled={locked}
                />
              </form>
              {catalog.isError && <p role="alert">{catalog.error.message}</p>}
              {query.trim() && (
                <div className="pos-results">
                  {(catalog.data?.items ?? []).map((row) => (
                    <button
                      key={`${row.item_id ?? row.charge_code}:${row.unit}`}
                      className="pos-result"
                      disabled={locked}
                      onClick={() => {
                        change(addToCart(cart, toEntry(row)));
                        setQuery('');
                      }}
                    >
                      <strong>{text(row.name)}</strong>
                      <small>
                        {text(row.sku || row.charge_code)} {text(row.unit)}
                      </small>
                      <span className="pos-price">
                        <Money value={row.unit_price} />
                      </span>
                    </button>
                  ))}
                  {catalog.isSuccess && catalog.data.items.length === 0 && <p>No matching items.</p>}
                </div>
              )}
              <div className="pos-keys">
                {till.quick_keys.map((row) => (
                  <button
                    key={row.id}
                    disabled={locked || (row.unit_price == null && row.open_price !== true)}
                    onClick={() => change(addToCart(cart, toEntry(row)))}
                  >
                    {text(row.label)}
                    <small>
                      <Money value={row.unit_price} />
                    </small>
                  </button>
                ))}
              </div>
              {!query.trim() && !till.quick_keys.length && (
                <p className="pos-muted">Search for a product to add it to the sale.</p>
              )}
            </div>
          </section>
          <section className="pos-pane" aria-label="Current sale">
            <header>
              <h3>Current sale</h3>
            </header>
            {cart.exchangeReturnId && <p className="pos-notice">Exchange sale</p>}
            <div className="pos-customer">
              <strong>
                {cart.customerName ||
                  text(quote?.customer?.name) ||
                  (cart.customerId ? 'Named customer' : 'Walk-in customer')}
              </strong>
              <button
                className="button secondary"
                disabled={locked || !online}
                onClick={() => setSearchCustomers(true)}
              >
                Choose customer
              </button>
            </div>
            {!cart.lines.length && (
              <p className="pos-pane-body pos-muted">Add a product to start the sale.</p>
            )}
            <ul className="pos-cart">
              {cart.lines.map((line, index) => (
                <li className="pos-line" key={line.key}>
                  <div className="pos-line-name">
                    <strong>{line.description}</strong>
                    <small>
                      {line.sku} {line.unit}
                    </small>
                  </div>
                  <input
                    aria-label={`Quantity for ${line.description}`}
                    inputMode="decimal"
                    value={line.quantity}
                    disabled={locked}
                    onChange={(e) => change(updateLine(cart, line.key, { quantity: e.target.value }))}
                  />
                  <div className="pos-line-amount">
                    <Money value={quote?.lines[index]?.gross_amount ?? line.unitPrice ?? line.listPrice} />
                  </div>
                  <button
                    className="icon-button"
                    aria-label={`Remove ${line.description}`}
                    disabled={locked || !online}
                    onClick={() => setVoidDraft(line)}
                  >
                    <Trash2 size={16} />
                  </button>
                  <div className="pos-line-extra">
                    <label>
                      {line.openPrice ? 'Unit price' : 'Price override'}{' '}
                      <input
                        inputMode="decimal"
                        placeholder={line.listPrice}
                        value={line.unitPrice ?? ''}
                        disabled={locked}
                        onChange={(e) =>
                          change(updateLine(cart, line.key, { unitPrice: e.target.value || null }))
                        }
                      />
                    </label>
                    <label>
                      Discount %{' '}
                      <input
                        inputMode="decimal"
                        value={line.discountPct ?? ''}
                        disabled={locked}
                        onChange={(e) =>
                          change(updateLine(cart, line.key, { discountPct: e.target.value || null }))
                        }
                      />
                    </label>
                  </div>
                </li>
              ))}
            </ul>
            {cart.lines.length > 0 && (
              <div className="pos-pane-body">
                <label>
                  Sale discount %{' '}
                  <input
                    className="pos-input"
                    inputMode="decimal"
                    value={cart.saleDiscountPct ?? ''}
                    disabled={locked}
                    onChange={(e) => change({ ...cart, saleDiscountPct: e.target.value || null })}
                  />
                </label>
              </div>
            )}
            {quote && (
              <div className="pos-totals">
                <span>Tax</span>
                <b>
                  <Money value={quote.tax_amount} />
                </b>
                <span className="pos-grand">Total</span>
                <b className="pos-grand">
                  <Money value={quote.total_amount} />
                </b>
              </div>
            )}
            {cart.lines.length > 0 && problem && <p className="pos-notice">{problem}</p>}
            <div className="pos-actions">
              <button
                className="button secondary"
                disabled={locked || !online}
                aria-keyshortcuts="F8"
                onClick={() => {
                  setParkNow(false);
                  setDialog('parked');
                }}
              >
                Parked sales
              </button>
              <button
                className="button secondary"
                disabled={locked || !online}
                onClick={() => setDialog('pickups')}
              >
                Pickup orders
              </button>
              {cart.lines.length > 0 && !cart.parkedId && !cart.exchangeReturnId && (
                <button
                  className="button secondary"
                  disabled={locked || !online || !cart.customerId || !!problem}
                  title={cart.customerId ? undefined : 'Select a named customer first'}
                  onClick={() => void bookPickup()}
                >
                  Book pickup
                </button>
              )}
              {(cart.lines.length > 0 || cart.exchangeReturnId) && (
                <button
                  className="button secondary"
                  disabled={locked || !online}
                  onClick={() => setVoidDraft('cart')}
                >
                  Cancel sale
                </button>
              )}
              <button
                className="button primary pos-pay"
                disabled={locked || !online || !!problem}
                aria-keyshortcuts="F4"
                onClick={() => void reviewPayment()}
              >
                Review &amp; pay
              </button>
            </div>
            <p className="pos-pane-body pos-keys-hint">
              <kbd>F2</kbd> search · <kbd>F4</kbd> pay · <kbd>F8</kbd> park · <kbd>Esc</kbd> clear or close
            </p>
          </section>
        </div>
      )}
      {searchCustomers && (
        <Overlay title="Choose customer" onClose={() => setSearchCustomers(false)}>
          <div className="pos-form">
            <label>
              Search by name{' '}
              <input value={customerQuery} onChange={(e) => setCustomerQuery(e.target.value)} />
            </label>
            <button
              className="button secondary"
              onClick={() => {
                change({ ...cart, customerId: null, customerName: '' });
                setSearchCustomers(false);
              }}
            >
              Walk-in customer
            </button>
            {customers.isError && <p role="alert">{customers.error.message}</p>}
            <div className="pos-results">
              {customers.data?.items.map((customer) => (
                <button
                  key={customer.id}
                  className="pos-result"
                  onClick={() => {
                    change({ ...cart, customerId: customer.id, customerName: text(customer.name) });
                    setSearchCustomers(false);
                  }}
                >
                  <strong>{text(customer.name)}</strong>
                </button>
              ))}
            </div>
          </div>
        </Overlay>
      )}
      {voidDraft && (
        <ReasonDialog
          title={voidDraft === 'cart' ? 'Cancel current sale' : `Remove ${voidDraft.description}`}
          submit={voidDraft === 'cart' ? 'Cancel sale' : 'Remove item'}
          onClose={() => setVoidDraft(null)}
          run={async (reason, key) => {
            const line = voidDraft === 'cart' ? null : voidDraft;
            const lines = line ? [line] : cart.lines;
            const estimated = lines.reduce((total, row) => {
              const quantity = validQuantity(row.quantity) ?? 0n;
              const unitPrice = serverCents(row.unitPrice ?? row.listPrice);
              return total + (quantity * unitPrice + 500000n) / 1000000n;
            }, 0n);
            const amount = line ? quote?.lines[cart.lines.indexOf(line)]?.gross_amount : quote?.total_amount;
            const quantity = line && validQuantity(line.quantity);
            await request(
              '/pos/voids',
              {
                sessionId,
                kind: line ? 'LINE' : 'CART',
                description: (line?.description || 'Current sale').slice(0, 200),
                quantity: quantity ? fromMicros(quantity) : null,
                amount: centsToDecimal(amount == null ? estimated : serverCents(amount)),
                reason,
              },
              key,
            );
            change(line ? removeLine(cart, line.key) : emptyCart());
            void refresh();
          }}
        />
      )}
      {approval && (
        <OverrideDialog
          registerId={registerId}
          requirement={approval}
          onClose={() => setApproval(null)}
          onGranted={(granted) => {
            const approvals = [...cart.approvals, granted];
            const next = { ...cart, approvals };
            setCart(next);
            saveCart(storageKey, next);
            const [remaining] = missingApprovals(quote?.overrides ?? [], approvals);
            setApproval(null);
            if (!remaining) setPaying(true);
          }}
        />
      )}
      {dialog === 'book' && quote && (
        <BookPickup
          cart={cart}
          quote={quote}
          sessionId={sessionId}
          online={online}
          onClose={() => setDialog(null)}
          onBooked={(result) => {
            change(emptyCart());
            notify(
              result.advance_receipt
                ? `Pickup ${result.number} booked. Advance receipt ${result.advance_receipt}.`
                : `Pickup ${result.number} booked.`,
            );
            void refresh();
          }}
        />
      )}
      {dialog === 'pickups' && (
        <PickupOrders
          registerId={registerId}
          sessionId={sessionId}
          canCollect={!cart.lines.length && !cart.exchangeReturnId}
          online={online}
          onCollect={reviewPickup}
          onClose={() => setDialog(null)}
        />
      )}
      {paying && quote && (
        <PayDialog
          total={serverCents(collecting ? quote.balance_due : quote.total_amount)}
          methods={till.methods}
          named={!!cart.customerId || !!collecting}
          storeCredit={quote.store_credit == null ? null : serverCents(quote.store_credit)}
          pickup={
            collecting
              ? {
                  number: collecting.number,
                  advance: serverCents(quote.pickup_advance),
                  bookedTotal: serverCents(collecting.quoted_total),
                  lines: quote.lines,
                }
              : undefined
          }
          online={online}
          pending={busy}
          error={error}
          onClose={() => {
            setPaying(false);
            if (collecting) {
              setCollecting(null);
              setQuote(null);
            }
          }}
          onPay={(tenders: TenderDraft[]) => {
            const total = centsToDecimal(serverCents(quote.total_amount));
            void complete({
              key: newRequestKey(),
              startedAt: new Date().toISOString(),
              total,
              body: {
                sessionId,
                cart: collecting?.cart ?? cartBody(cart),
                tenders: tenderBody(tenders),
                expectedTotal: total,
                parkedId: cart.parkedId,
                exchangeReturnId: cart.exchangeReturnId,
                pickupId: collecting?.id,
              },
            });
          }}
        />
      )}
      {receipt && (
        <Overlay title={`Receipt ${text(receipt.sale.number)}`} onClose={() => setReceipt(null)}>
          <div className="pos-form">
            <strong>
              Sale completed · <Money value={receipt.sale.total_amount} />
            </strong>
            <div>
              Change <Money value={receipt.sale.change_amount} dash={false} />
            </div>
          </div>
          <div className="dialog-footer">
            <button className="button secondary" onClick={() => setReceipt(null)}>
              Done
            </button>
            <button className="button primary" onClick={() => printHtml(receiptHtml(receipt))}>
              Print receipt
            </button>
          </div>
        </Overlay>
      )}
      {dialog === 'close' && (
        <CloseSession
          sessionId={sessionId}
          methods={till.methods}
          onClose={() => setDialog(null)}
          onDone={() => {
            void refresh();
            notify('Session closed successfully. See Sessions for the count report.');
          }}
        />
      )}
      {dialog === 'cash' && (
        <CashMovement
          sessionId={sessionId}
          registerId={registerId}
          limit={till.register?.cash_out_limit}
          onClose={() => setDialog(null)}
          onDone={() => {
            void refresh();
            notify('Drawer activity recorded successfully.');
          }}
        />
      )}
      {dialog === 'return' && (
        <ReturnSale
          sessionId={sessionId}
          registerId={registerId}
          methods={till.methods}
          onClose={() => setDialog(null)}
          onExchange={
            cart.lines.length === 0
              ? (id, customerId, customerName) =>
                  change({ ...emptyCart(), exchangeReturnId: id, customerId, customerName })
              : undefined
          }
        />
      )}
      {xReport && <XReport sessionId={sessionId} onClose={() => setXReport(false)} />}
      {dialog === 'parked' && (
        <ParkedSales
          parkNow={parkNow}
          till={till}
          sessionId={sessionId}
          registerId={registerId}
          cart={cart}
          onChange={change}
          onClose={() => setDialog(null)}
        />
      )}
    </>
  );
}

/** The X report of the cashier's open session (blind: no expected cash or tender totals before the count). */
function XReport({ sessionId, onClose }: { sessionId: string; onClose: () => void }) {
  const report = useQuery({
    queryKey: [POS, 'sessions', sessionId],
    queryFn: ({ signal }) =>
      request<SessionReport>(`/pos/sessions/${encodeURIComponent(sessionId)}`, undefined, undefined, {
        signal,
      }),
  });
  return (
    <Overlay wide title="X report" onClose={onClose}>
      <div className="pos-pane-body">
        {report.isPending && <p role="status">Loading report…</p>}
        {report.isError && <p role="alert">{report.error.message}</p>}
        {report.data && <SessionReportView report={report.data} />}
      </div>
      <div className="dialog-footer">
        <button className="button secondary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}
