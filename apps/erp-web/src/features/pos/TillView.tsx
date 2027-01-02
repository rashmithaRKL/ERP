import { useDeferredValue, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Cake, CirclePause, Scale, ShieldCheck, Zap } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { BACK_OFFICE, MANAGERS, POS, qs, usePosRefresh } from './api';
import type { PendingReceipt, Quote, Receipt, SessionReport, Till } from './api';
import {
  addToCart,
  cartBody,
  cartProblem,
  emptyCart,
  keepApprovals,
  missingApprovals,
  removeLine,
  tenderBody,
  updateLine,
} from './cart';
import type { Cart, CartLine, Entry, Requirement, TenderDraft } from './cart';
import { CurrentSale, StandbySale } from './CurrentSale';
import {
  clearPending,
  clearTill,
  completionAttempt,
  loadTill,
  resendOnReconnect,
  saveCart,
  savePending,
  completionFailure,
  tillKey,
} from './offline';
import { offlineCartProblem, offlineMethods, offlineQuote, offlineTenderProblem } from './offlineTill/core';
import { unlockCodeProblem, unlockSupported } from './offlineTill/pin';
import { useOfflineTill } from './offlineTill/useOfflineTill';
import { receiptHtml } from './receipt';
import { printReceipt } from './printer/printing';
import { useItemDetails } from './insights';
import { lookupFirst, pendingQuantity, scanProblem, splitQuantity } from './scanner';
import { ShortcutHelp } from './TillShortcuts';
import { useWedge } from './useWedge';
import type { PendingCompletion } from './offline';
import { OverrideDialog } from './OverrideDialog';
import { PayDialog } from './PayDialog';
import { useTransferMethods } from './bankTransfer';
import { BookPickup, PickupOrders } from './PickupOrders';
import { CourierRemittance } from './CourierRemittance';
import type { PickupKind, SavedPickup } from './PickupOrders';
import { pickupLinesParam } from './cakeOrders';
import type { PickupSelection } from './cakeOrders';
import { PosHistory, SessionReportView } from './PosHistory';
import { posPanel } from './shellNav';
import { recoveryLink, shiftBlock } from './shiftRecovery';
import { ReceiptRecovery } from './ReceiptRecovery';
import { ReturnSale } from './ReturnSale';
import { estimateSale, panelDialog, payPreset, prescriptionNotice, tenderTiles, toEntry } from './sale';
import type { PanelDialog, TileKey } from './sale';
import { addUnitToCart } from '../serials/tillUnits';
import { BrowseCatalog, SaleCatalog } from './SaleCatalog';
import { WeightSale } from './SaleDialogs';
import { Money, PosDialog, str } from './shared';
import { setRegisterLocked, transferSession, useRegisterChoice, useTillQuery } from './terminalStatus';
import { CashMovement, CloseSession, MyShift, ParkedSales } from './TillActions';
import { noSaleNeedsApproval, quantityReduction, voidLimit } from './controls';
import type { VoidDraft } from './controls';
import { VoidDialog } from './VoidDialog';
import './pos-sale.css';
import { useLocale } from '../i18n/LocaleProvider';

export default function TillView() {
  const { t } = useLocale();
  const [registerId, selectRegister, explicit] = useRegisterChoice();
  const till = useTillQuery(registerId, true, explicit);
  if (till.isError && !till.data)
    return <Empty title={t('Could not load the till')} body={till.error.message} />;
  if (!till.data) return <p role="status">{t('Loading registers…')}</p>;
  if (!till.data.register)
    return (
      <Empty
        title={t('No registers available')}
        body={t('Ask a POS manager to set up a register or assign you to one.')}
      />
    );
  const id = till.data.register.id;
  return <TillRegister key={id} till={till.data} registerId={id} selectRegister={selectRegister} />;
}

type Dialog = 'open' | 'close' | 'cash' | 'book' | 'weight' | PanelDialog;

/** The value after it has stopped changing for `delay` ms (the live quote waits for the cashier to stop typing). */
function useSettled<T>(value: T, delay: number): T {
  const [settled, setSettled] = useState(value);
  useEffect(() => {
    const timer = window.setTimeout(() => setSettled(value), delay);
    return () => window.clearTimeout(timer);
  }, [value, delay]);
  return settled;
}

function TillRegister({
  till,
  registerId,
  selectRegister,
}: {
  till: Till;
  registerId: string;
  selectRegister: (id: string) => void;
}) {
  const { t } = useLocale();
  const { user, notify, can } = useWorkspace();
  const refresh = usePosRefresh();
  const ownShift = !!till.session && till.session_is_mine === true && !till.session_stale;
  // V123: offline when the browser is, or when the server stops answering; the till then sells from its pack.
  const offlineTill = useOfflineTill({
    owner: { tenantId: user.tenant.id, userId: user.id },
    registerId,
    sessionId: ownShift ? text(till.session?.id) : '',
    enabled: ownShift,
    onMessage: notify,
  });
  const online = offlineTill.connected;
  const [unlockDialog, setUnlockDialog] = useState(false);
  const [params, updateParams] = useUrlParams();
  const storageKey = tillKey(user.tenant.id, user.id, registerId);
  const [saved] = useState(() => loadTill(storageKey));
  const [cart, setCart] = useState(saved.cart);
  // The latest cart, for scans answered after a later scan already changed it.
  const cartRef = useRef(saved.cart);
  useEffect(() => {
    cartRef.current = cart;
  }, [cart]);
  const [pending, setPending] = useState(saved.pending);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const [searchCustomers, setSearchCustomers] = useState(false);
  const [bookAfterCustomer, setBookAfterCustomer] = useState(false);
  const [bookingKind, setBookingKind] = useState<PickupKind>('CAKE');
  const [customerQuery, setCustomerQuery] = useState('');
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const [quote, setQuote] = useState<Quote | null>(null);
  const [collecting, setCollecting] = useState<SavedPickup | null>(null);
  const [paying, setPaying] = useState(false);
  const [approval, setApproval] = useState<Requirement | null>(null);
  const [approvalOnly, setApprovalOnly] = useState(false);
  const [lastReceipt, setLastReceipt] = useState<PendingReceipt | null>(null);
  const [showReceipt, setShowReceipt] = useState(false);
  const [resolvedReceiptId, setResolvedReceiptId] = useState('');
  const receiptCandidate = lastReceipt ?? till.unprinted_receipt;
  const receipt = !pending && receiptCandidate?.id !== resolvedReceiptId ? receiptCandidate : null;
  const [voidDraft, setVoidDraft] = useState<VoidDraft | null>(null);
  const [xReport, setXReport] = useState(false);
  const [parkNow, setParkNow] = useState(false);
  const [tileChoice, setTileChoice] = useState<TileKey | null>(null);
  const [cashReceived, setCashReceived] = useState('');
  const [help, setHelp] = useState(false);
  const searchInput = useRef<HTMLInputElement>(null);
  const scanning = useRef(false);
  /** Scans waiting for the one being looked up (a scanner can send the next code before the first answer). */
  const scanQueue = useRef<{ code: string; quantity: string | null }[]>([]);
  /** A completion request is on its way (set synchronously, so a double click or double Enter sends nothing more). */
  const inFlight = useRef(false);
  // A pending completion found after a reload is checked as soon as the till is online, like a reconnect.
  const wasOnline = useRef(saved.pending ? false : online);
  // F2 search, F4 pay, F8 park, Esc clears the search: one window listener calling the latest handler.
  const shortcuts = useRef<(event: KeyboardEvent) => void>(() => undefined);
  useEffect(() => {
    const listener = (event: KeyboardEvent) => shortcuts.current(event);
    window.addEventListener('keydown', listener);
    return () => window.removeEventListener('keydown', listener);
  }, []);
  const sessionId = text(till.session?.id);
  const transferSessionId = transferSession(till, can(...BACK_OFFICE));
  const transferMethods = useTransferMethods(
    transferSessionId,
    !!transferSessionId && till.methods.some((method) => method.type === 'BANK'),
  );
  const maySell = !!sessionId && till.session_is_mine === true && !till.session_stale;
  const block = shiftBlock(till, can(...MANAGERS), t);
  const recoverAction = block?.recover && (
    <button
      type="button"
      className="button primary"
      onClick={() => updateParams(recoveryLink(registerId, sessionId))}
    >
      {t('Recover shift')}
    </button>
  );
  const locked = busy || !!pending;
  const ownCounter = till.registers.find((r) => r.id === till.own_session_register_id && r.id !== registerId);
  const returnToShift = ownCounter && (
    <button
      type="button"
      className="button primary"
      disabled={locked || !online}
      onClick={() => selectRegister(text(ownCounter.id))}
    >
      {t('Go to {register}', { register: text(ownCounter.name) })}
    </button>
  );
  const otherMessage = ownCounter
    ? t('Close your shift at {register} before opening another one.', { register: text(ownCounter.name) })
    : '';

  // A payment awaiting its answer locks the till offline too: it may have been recorded.
  const sellingOffline = !online && offlineTill.ready && !pending;
  const offlinePack = sellingOffline ? offlineTill.pack : null;
  // The connection came back while an offline payment was open: review again at the server's prices.
  useEffect(() => {
    if (online && paying && !quote && !pending && !busy) setPaying(false);
  }, [online, paying, quote, pending, busy]);
  useEffect(() => {
    setRegisterLocked(locked);
    return () => setRegisterLocked(false);
  }, [locked]);
  const quotePath = `/pos/registers/${encodeURIComponent(registerId)}/quote`;
  const deferredCustomer = useDeferredValue(customerQuery.trim());
  const customers = useQuery({
    queryKey: [POS, 'customers', deferredCustomer],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/pos/customers' + qs({ q: deferredCustomer }), undefined, undefined, {
        signal,
      }),
    enabled: online && searchCustomers,
  });

  const problem = cartProblem(cart, t);
  const cartDetails = useItemDetails(
    registerId,
    cart.lines.map((line) => line.itemId ?? ''),
    online && maySell,
  );
  // The live quote: the server prices the cart as it is edited, so the panel shows real tax and totals before Pay.
  const body = JSON.stringify(cartBody(cart));
  const settledBody = useSettled(body, 350);
  const quotable = online && maySell && !pending && cart.lines.length > 0 && !problem;
  const live = useQuery({
    queryKey: [POS, 'quote', registerId, settledBody],
    queryFn: ({ signal }) =>
      request<Quote>(quotePath, JSON.parse(settledBody) as unknown, undefined, { signal }),
    enabled: quotable && settledBody === body,
    retry: false,
    staleTime: 30_000,
  });
  const liveQuote = quotable && settledBody === body ? (live.data ?? null) : null;
  const shownQuote = collecting ? null : (quote ?? liveQuote);
  const missing = shownQuote ? missingApprovals(shownQuote.overrides, cart.approvals) : [];
  const estimate = estimateSale(cart);
  const tiles = tenderTiles(till.methods);
  const tile = tiles.find((t) => t.key === tileChoice)?.key ?? tiles[0]?.key ?? null;

  const panel = posPanel(params.get('panel'));
  const panelResult = panelDialog(
    panel,
    {
      maySell,
      hasSession: !!till.session,
      locked,
      blocked: !!block,
    },
    t,
  );
  const panelOpen = panelResult && 'dialog' in panelResult ? panelResult.dialog : null;
  const panelProblem = panelResult && 'problem' in panelResult ? panelResult.problem : '';
  const active = dialog ?? panelOpen;
  function closeDialog() {
    setDialog(null);
    setParkNow(false);
  }

  function showSale() {
    closeDialog();
    if (panel) updateParams({ panel: null, receipt: null });
  }

  function change(next: Cart) {
    cartRef.current = next;
    setCart(next);
    saveCart(storageKey, next);
    setQuote(null);
    setError('');
    if (!next.lines.length) setCashReceived('');
  }

  /** A line's value now: the live quote's amount when it prices this cart, else the estimate. */
  function lineCents(line: CartLine): bigint {
    const index = cart.lines.indexOf(line);
    const quoted = shownQuote?.lines[index]?.gross_amount;
    return quoted != null ? serverCents(quoted) : (estimate.lines[index] ?? 0n);
  }

  /** The value a void removes (sent as `amount`). */
  function voidAmount(draft: VoidDraft): string {
    if (draft.kind === 'CART')
      return centsToDecimal(shownQuote ? serverCents(shownQuote.total_amount) : estimate.subtotal);
    if (draft.kind === 'LINE') return centsToDecimal(lineCents(draft.line));
    return quantityReduction(draft.line.quantity, draft.quantity, lineCents(draft.line))?.amount ?? '0.00';
  }

  function add(entry: Entry, quantity?: string) {
    const reminder = prescriptionNotice(entry, cartRef.current.lines);
    change(addToCart(cartRef.current, entry, quantity));
    if (reminder) notify(reminder);
  }

  /** A tapped tile or chosen result: the quantity typed before it ("6*") applies, then the search clears. */
  function addRow(row: Row) {
    const { quantity } = splitQuantity(query);
    if (quantity) setQuery('');
    add(toEntry(row), quantity ?? undefined);
  }

  /** Queues a scanned code; codes are looked up one after another and each adds its item. */
  function lookUp(code: string, quantity: string | null) {
    scanQueue.current.push({ code, quantity });
    void drainScans();
  }

  async function drainScans() {
    if (scanning.current) return;
    scanning.current = true;
    setError('');
    try {
      while (scanQueue.current.length) {
        const { code, quantity } = scanQueue.current.shift()!;
        try {
          const { found } = sellingOffline
            ? await offlineFound(code)
            : await lookupFirst(code, (candidate) =>
                request<Row>('/pos/scan' + qs({ registerId, code: candidate })),
              );
          // V122: a unit's own code adds that exact unit (each code sells once).
          if (found.unit_serial) {
            const unit = addUnitToCart(cartRef.current, toEntry(found), text(found.unit_serial));
            if (unit.problem) setError(unit.problem);
            else change(unit.cart);
            continue;
          }
          // A weight label carries its own quantity; a "6*" prefix multiplies packed items only.
          add(toEntry(found), found.quantity != null ? text(found.quantity) : (quantity ?? '1'));
        } catch (err) {
          const failure = err as Error & { status?: number };
          setError(scanProblem(code, failure.status, failure.message));
        }
      }
    } finally {
      scanning.current = false;
    }
  }

  /** V123: a scan looked up in the offline pack (a unit's own code once per device). */
  async function offlineFound(code: string): Promise<{ found: Row }> {
    const result = await offlineTill.lookup(code);
    if ('problem' in result) throw Object.assign(new Error(result.problem), { status: result.status });
    return { found: result.unitSerial ? { ...result.row, unit_serial: result.unitSerial } : result.row };
  }

  /** The search form's Enter: the field's code (after any "6*") is looked up as a barcode. */
  function scan(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const { quantity, rest } = splitQuantity(query);
    if (locked || (!online && !sellingOffline) || !rest) return;
    setQuery('');
    lookUp(rest, quantity);
    searchInput.current?.focus();
  }

  // Keyboard-wedge scans with focus anywhere on the sale screen (a tile, a button, a cart field).
  useWedge({
    enabled: !panel && maySell,
    searchInput,
    onScan: (code) => {
      if (locked) setError(t('Finish or check the payment in progress before scanning the next item.'));
      else if (!online && !sellingOffline)
        setError(offlineTill.problem || t('Reconnect to scan: the cart stays on this device.'));
      else {
        const quantity = pendingQuantity(query);
        if (quantity) setQuery('');
        lookUp(code, quantity);
      }
    },
    onBlocked: (code) => {
      // The completed-sale window is the only one open: the next customer's first scan closes it and is added.
      const onlyReceipt =
        showReceipt &&
        receipt &&
        !active &&
        !paying &&
        !approval &&
        !voidDraft &&
        !searchCustomers &&
        !xReport &&
        !help;
      if (onlyReceipt && online && !locked) {
        setShowReceipt(false);
        lookUp(code, null);
      } else notify(t('Scan {code} was not added. Close the open window first, then scan again.', { code }));
    },
    onType: (typed) => {
      if (locked) return;
      setQuery((current) => current + typed);
      searchInput.current?.focus();
    },
  });

  async function reviewPayment() {
    if (receipt) {
      setShowReceipt(true);
      return;
    }
    if (!online && offlinePack) {
      if (locked || !maySell || cartProblem(cart)) return;
      const reason =
        offlineCartProblem(cart, offlinePack, new Date(), t) ||
        offlineQuote(cart, offlinePack, new Date(), t).problem;
      if (reason) setError(reason);
      else {
        setError('');
        setPaying(true);
      }
      return;
    }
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

  async function bookPickup(target: Cart = cart) {
    if (locked || !online || !maySell || !target.customerId || cartProblem(target)) return;
    setBusy(true);
    setError('');
    try {
      // V128: a booking is priced without today's markdowns.
      const priced = await request<Quote>(quotePath + qs({ markdowns: 'false' }), cartBody(target));
      if (priced.overrides.length) {
        setError(t('Remove price overrides or discounts that require supervisor approval before booking.'));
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

  async function reviewPickup(pickupId: string, selection?: PickupSelection[]) {
    if (receipt || locked || !online || !maySell) return;
    const pickup = await request<SavedPickup>(
      `/pos/pickups/${encodeURIComponent(pickupId)}` + qs({ registerId }),
    );
    const pickupLines = selection?.length ? pickupLinesParam(selection) : undefined;
    const priced = await request<Quote>(quotePath + qs({ pickupId, pickupLines }), pickup.cart);
    setCollecting(
      selection?.length ? { ...pickup, selection, version: priced.pickup_version ?? pickup.version } : pickup,
    );
    setQuote(priced);
    closeDialog();
    setPaying(true);
  }

  async function complete(attempt: PendingCompletion) {
    if (inFlight.current || !online) return;
    if (!pending && receipt) {
      setPaying(false);
      setShowReceipt(true);
      return;
    }
    inFlight.current = true;
    setBusy(true);
    setError('');
    setPending(attempt);
    savePending(storageKey, cart, attempt);
    try {
      const result = await request<Receipt>('/pos/sales', attempt.body, attempt.key);
      clearTill(storageKey);
      setPending(null);
      setCart(emptyCart());
      setCashReceived('');
      setQuote(null);
      setCollecting(null);
      setPaying(false);
      cartRef.current = emptyCart();
      if (result.sale.receipt_status === 'PENDING') {
        setLastReceipt({
          id: text(result.sale.id),
          number: text(result.sale.number),
          total_amount: result.sale.total_amount,
          change_amount: result.sale.change_amount,
          print_attempts: Number(result.sale.print_attempts ?? 0),
        });
        setShowReceipt(true);
      } else {
        notify(
          t('Sale {number} saved. Copies are available in Receipts.', { number: text(result.sale.number) }),
        );
      }
      void refresh();
    } catch (err) {
      const failure = completionFailure(err, pending?.key === attempt.key);
      offlineTill.markUnreachable(err);
      if (failure === 'uncertain') {
        setPaying(false);
        setError(
          t('The sale may have been recorded. Retry to get its result before ringing up another sale.'),
        );
      } else if (failure === 'recovery') {
        // Midnight cut-over: the sale was not recorded. Keep the cart and the pending payment for after recovery.
        setPaying(false);
        setError(
          t(
            'This shift now belongs to an earlier business date, so the sale was not recorded. The cart and payment stay saved on this device. Ask a POS manager to recover the shift.',
          ),
        );
        void refresh();
      } else {
        clearPending(storageKey);
        setPending(null);
        setPaying(false);
        setQuote(null);
        setCollecting(null);
        const next = { ...cart, approvals: [] };
        cartRef.current = next;
        setCart(next);
        saveCart(storageKey, next);
        setError((err as Error).message);
      }
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  /** V123: an offline sale: numbered from this device's block, saved on the device, printed at once. */
  async function completeOffline(tenders: TenderDraft[]) {
    if (inFlight.current || !offlinePack) return;
    const priced = offlineQuote(cart, offlinePack, new Date(), t);
    const reason =
      offlineCartProblem(cart, offlinePack, new Date(), t) ||
      offlineTenderProblem(tenders, t) ||
      priced.problem;
    if (reason) {
      setError(reason);
      return;
    }
    inFlight.current = true;
    setBusy(true);
    setError('');
    try {
      const sold = await offlineTill.sell(cart, tenders, priced);
      clearTill(storageKey);
      setCart(emptyCart());
      cartRef.current = emptyCart();
      setCashReceived('');
      setQuote(null);
      setPaying(false);
      try {
        await printReceipt(receiptHtml(sold.receipt));
      } catch {
        // A blocked print still leaves the sale saved; the cashier prints a copy once it has synced.
      }
      notify(
        t('Offline sale {number} saved on this device. It syncs when the network is back.', {
          number: sold.number,
        }),
      );
    } catch (err) {
      setError((err as Error).message);
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  // Back online (or reloaded) with a payment awaiting its answer: resend it with its saved key.
  useEffect(() => {
    const was = wasOnline.current;
    wasOnline.current = online;
    if (pending && resendOnReconnect(was, online, pending, inFlight.current)) void complete(pending);
  }, [online]);

  /** Hold Bill / F8: park the current sale, or open the parked bills when there is nothing to park. */
  function holdBill() {
    if (locked || !online) return;
    setParkNow(cart.lines.length > 0 && !cartProblem(cart) && !cart.parkedId);
    setDialog('parked');
  }

  function startPickup(kind: PickupKind) {
    setBookingKind(kind);
    if (!cart.lines.length) {
      showSale();
      setError(
        kind === 'CAKE'
          ? t('Add the cake to the sale first.')
          : t('Add products to the sale, then return to Reservations.'),
      );
      return;
    }
    if (cart.parkedId || cart.exchangeReturnId) {
      setError(t('Finish the resumed bill or exchange before booking a pickup.'));
      return;
    }
    if (!cart.customerId) {
      setBookAfterCustomer(true);
      setSearchCustomers(true);
      return;
    }
    void bookPickup();
  }

  function supervisorApproval() {
    const [first] = missing;
    if (first) {
      setApprovalOnly(true);
      setApproval(first);
      return;
    }
    const limit = text(till.register?.max_discount_pct);
    notify(
      cart.lines.length && !shownQuote
        ? t('The sale is still being priced. Try again in a moment.')
        : limit
          ? t(
              'Nothing in this sale needs approval. Discounts above {limit}%, price overrides and voids ask for a supervisor PIN when needed.',
              { limit },
            )
          : t(
              'Nothing in this sale needs approval. Discounts, price overrides and voids ask for a supervisor PIN when needed.',
            ),
    );
  }

  const idle =
    !active &&
    !paying &&
    !approval &&
    !voidDraft &&
    !searchCustomers &&
    !(showReceipt && receipt) &&
    !xReport &&
    !help;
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
      holdBill();
    } else if (event.key === 'F3') {
      event.preventDefault();
      const last = document.getElementById(`pos-qty-${cart.lines.length - 1}`) as HTMLInputElement | null;
      last?.focus();
      last?.select();
    } else if (event.key === 'F7') {
      event.preventDefault();
      if (cart.lines.length) document.getElementById('pos-sale-discount-input')?.focus();
    } else if (event.key === 'F9') {
      event.preventDefault();
      if (!locked && online) setSearchCustomers(true);
    } else if (event.key === 'F1') {
      event.preventDefault();
      setHelp(true);
    } else if (event.key === 'Escape' && query) {
      event.preventDefault();
      setQuery('');
    }
  };
  const notices = (
    <>
      {!online && sellingOffline && (
        <p className="pos-sale-notice offline" role="status">
          <strong>
            {offlineTill.shopServer
              ? t('Cloud offline · selling through {server}', { server: offlineTill.shopServer.name })
              : t('Offline · selling from this device')}
          </strong>{' '}
          {t(
            "({age}). Cash and card only; receipts are numbered from this till's offline block ({left} left)",
            {
              age: offlineTill.age,
              left: offlineTill.remaining,
            },
          )}
          {offlineTill.queued ? ` · ${t('{count} waiting to sync', { count: offlineTill.queued })}` : ''}
          {offlineTill.shopServer?.queued
            ? ` · ${t('{count} held by the shop server for the cloud', { count: offlineTill.shopServer.queued })}`
            : ''}
          .
        </p>
      )}
      {!online && !sellingOffline && (
        <p className="pos-sale-notice offline" role="status">
          {t('Offline. Your cart is saved on this device.')}{' '}
          {pending
            ? t('Reconnect to check the payment in progress.')
            : offlineTill.problem || t('Reconnect to take payment.')}
        </p>
      )}
      {online && maySell && (offlineTill.queued > 0 || offlineTill.syncing) && (
        <p className="pos-sale-notice offline" role="status">
          {offlineTill.syncing
            ? t('Syncing offline sales…')
            : t('{count} offline sales waiting to sync.', { count: offlineTill.queued })}{' '}
          {!offlineTill.syncing && (
            <button
              type="button"
              className="button secondary small"
              onClick={() => void offlineTill.syncNow()}
            >
              {t('Sync now')}
            </button>
          )}
        </p>
      )}
      {offlineTill.rejected.length > 0 && (
        <p className="pos-sale-notice error" role="alert">
          {offlineTill.rejected.length === 1
            ? t(
                '1 offline sale was refused by the server and is kept on this device ({numbers}): {reason}.',
                {
                  numbers: offlineTill.rejected.map((sale) => sale.number).join(', '),
                  reason: offlineTill.rejected[0].failure ?? '',
                },
              )
            : t(
                '{count} offline sales were refused by the server and are kept on this device ({numbers}): {reason}.',
                {
                  count: offlineTill.rejected.length,
                  numbers: offlineTill.rejected.map((sale) => sale.number).join(', '),
                  reason: offlineTill.rejected[0].failure ?? '',
                },
              )}{' '}
          {t('Show a POS manager.')}
        </p>
      )}
      {online && maySell && !offlineTill.problem && (
        <p className="pos-sale-offline-ready" role="status">
          {t('Offline ready · {age}', { age: offlineTill.age })} ·{' '}
          <button type="button" className="text-button" onClick={() => setUnlockDialog(true)}>
            {offlineTill.unlockSet ? t('Change offline unlock code') : t('Set an offline unlock code')}
          </button>
        </p>
      )}
      {unlockDialog && (
        <PosDialog
          title={t('Offline unlock code')}
          subtitle={t(
            'Opens this till on this device when the app starts without a connection. Kept here only as a salted hash; the server never sees it.',
          )}
          submit={t('Save code')}
          onClose={() => setUnlockDialog(false)}
          run={async (form) => {
            if (!unlockSupported())
              throw new Error(t('This browser can keep an unlock code only over HTTPS or on localhost.'));
            const pin = str(form, 'pin');
            const problem = unlockCodeProblem(pin, t);
            if (problem) throw new Error(problem);
            if (pin !== str(form, 'repeat')) throw new Error(t('The two codes are not the same.'));
            await offlineTill.saveUnlock(pin, { name: text(user.name), tenantName: text(user.tenant.name) });
            notify(t('Offline unlock code saved on this device.'));
          }}
        >
          <label>
            {t('Code (6 to 12 digits)')}{' '}
            <input name="pin" type="password" inputMode="numeric" autoComplete="new-password" required />
          </label>
          <label>
            {t('Repeat the code')}{' '}
            <input name="repeat" type="password" inputMode="numeric" autoComplete="new-password" required />
          </label>
        </PosDialog>
      )}
      {pending && !paying && (
        <div className="pos-pending" role="status">
          <strong>{t('Payment awaiting confirmation')}</strong>
          <Money value={pending.total} />
          <button
            className="button primary"
            disabled={!online || busy}
            onClick={() => void complete(pending)}
          >
            {t('Check payment')}
          </button>
        </div>
      )}
      {receipt && !paying && (
        <div className="pos-pending" role="status">
          <strong>{t('Sale {number} saved · receipt not printed', { number: receipt.number })}</strong>
          {(till.unprinted_receipts ?? 0) > 1 && (
            <span>{t('{count} to resolve', { count: till.unprinted_receipts ?? 0 })}</span>
          )}
          <button
            type="button"
            className="button secondary"
            disabled={busy}
            onClick={() => setShowReceipt(true)}
          >
            {t('Resolve receipt')}
          </button>
        </div>
      )}
      {error && !paying && (
        <p className="pos-sale-notice error" role="alert">
          {error}
        </p>
      )}
      {!error && !paying && live.isError && quotable && settledBody === body && (
        <p className="pos-sale-notice error" role="alert">
          {live.error.message}
        </p>
      )}
      {panelProblem && (
        <p className="pos-sale-notice" role="alert">
          {block && <>{block.body} </>}
          {panelProblem} {recoverAction}{' '}
          <button type="button" className="button secondary" onClick={() => updateParams({ panel: null })}>
            {t('Dismiss')}
          </button>
        </p>
      )}
    </>
  );
  return (
    <>
      {panel && (
        <section className="pos-workspace-section">
          {notices}
          {panelOpen === 'parked' && (
            <ParkedSales
              embedded
              till={till}
              sessionId={sessionId}
              registerId={registerId}
              cart={cart}
              onChange={change}
              onClose={showSale}
              onResume={showSale}
            />
          )}
          {(panelOpen === 'pickups' || panelOpen === 'reservations') && (
            <PickupOrders
              key={panelOpen}
              embedded
              kind={panelOpen === 'pickups' ? 'CAKE' : 'RESERVATION'}
              registerId={registerId}
              sessionId={sessionId}
              canCollect={!receipt && !cart.lines.length && !cart.exchangeReturnId}
              online={online}
              onCollect={reviewPickup}
              onBook={() => startPickup(panelOpen === 'pickups' ? 'CAKE' : 'RESERVATION')}
              onClose={showSale}
            />
          )}
          {panelOpen === 'return' && (
            <ReturnSale
              key={params.get('receipt') ?? ''}
              embedded
              receiptNumber={params.get('receipt') || undefined}
              sessionId={sessionId}
              registerId={registerId}
              methods={till.methods}
              onClose={showSale}
              onExchange={
                cart.lines.length === 0
                  ? (id, customerId, customerName) =>
                      change({ ...emptyCart(), exchangeReturnId: id, customerId, customerName })
                  : undefined
              }
            />
          )}
          {panelOpen === 'courier' && (
            <CourierRemittance registerId={registerId} sessionId={sessionId} online={online && !locked} />
          )}
          {panelOpen === 'shift' && (
            <>
              <MyShift
                till={till}
                online={online && !locked}
                canClose={!cart.lines.length && !pending}
                otherShift={
                  ownCounter && (
                    <>
                      {otherMessage}
                      {returnToShift}
                    </>
                  )
                }
                onOpenSession={() => setDialog('open')}
                onCashMovement={() => setDialog('cash')}
                onXReport={() => setXReport(true)}
                onCloseSession={() => setDialog('close')}
              />
              <h3 className="pos-pane-body">{t('Shift history')}</h3>
              <PosHistory kind="sessions" registerId={registerId} />
            </>
          )}
        </section>
      )}
      {!panel && !maySell && (pending || !online) && <div className="pos-sale-idle">{notices}</div>}
      {!panel && !maySell && !pending && online && (
        <div className="pos-sale pos-browse">
          <div className="pos-sale-notes">{notices}</div>
          <StandbySale
            tiles={tiles}
            title={block?.title ?? (till.session ? t('Register in use') : t('No open session'))}
            message={
              block?.body ??
              (till.session
                ? t(
                    'This register is open under {cashier}. Ask them to close the shift or select another assigned register.',
                    { cashier: text(till.session.cashier) || t('another cashier') },
                  )
                : otherMessage || t('Open the register with its starting cash amount to begin selling.'))
            }
          >
            {recoverAction || returnToShift}
            {!till.session && !till.register_recovery_pending && !ownCounter && (
              <button
                type="button"
                className="button primary"
                disabled={locked}
                onClick={() => setDialog('open')}
              >
                {t('Open session')}
              </button>
            )}
          </StandbySale>
          <BrowseCatalog registerId={registerId} quickKeys={till.quick_keys} />
        </div>
      )}
      {!panel && maySell && (
        <div className="pos-sale">
          <div className="pos-sale-notes">{notices}</div>
          <SaleCatalog
            registerId={registerId}
            quickKeys={till.quick_keys}
            online={online}
            offlineItems={offlinePack?.items}
            locked={locked}
            query={query}
            onQuery={setQuery}
            onScan={scan}
            inputRef={searchInput}
            onAdd={addRow}
          >
            <section className="pos-sale-quick" aria-labelledby="pos-sale-quick-title">
              <h3 id="pos-sale-quick-title">
                <Zap size={18} aria-hidden="true" /> {t('Quick Actions')}
              </h3>
              <div className="pos-sale-quick-row">
                <button type="button" disabled={locked || !online} aria-keyshortcuts="F8" onClick={holdBill}>
                  <CirclePause size={24} aria-hidden="true" />
                  <span>
                    <strong>{t('Hold bill')}</strong>
                    <small>
                      {cart.lines.length && !cart.parkedId
                        ? t('Park sale')
                        : t('Parked bills ({count})', { count: till.parked.length })}
                    </small>
                  </span>
                </button>
                <button type="button" disabled={locked || !online} onClick={() => setDialog('weight')}>
                  <Scale size={24} aria-hidden="true" />
                  <span>
                    <strong>{t('Weight-based sale')}</strong>
                    <small>{t('Scale label or weight')}</small>
                  </span>
                </button>
                <button
                  type="button"
                  disabled={locked || !online || !!cart.parkedId || !!cart.exchangeReturnId}
                  onClick={() => startPickup('CAKE')}
                >
                  <Cake size={24} aria-hidden="true" />
                  <span>
                    <strong>{t('Custom cake order')}</strong>
                    <small>{t('Book pickup')}</small>
                  </span>
                </button>
                <button type="button" disabled={locked || !online} onClick={supervisorApproval}>
                  <ShieldCheck size={24} aria-hidden="true" />
                  <span>
                    <strong>{t('Supervisor approval')}</strong>
                    <small>
                      {missing.length
                        ? t('{count} needed now', { count: missing.length })
                        : t('Discount / price / void')}
                    </small>
                  </span>
                  {missing.length > 0 && (
                    <span className="pos-sale-count" aria-hidden="true">
                      {missing.length}
                    </span>
                  )}
                </button>
              </div>
            </section>
          </SaleCatalog>
          <CurrentSale
            cart={cart}
            quote={shownQuote}
            quoting={quotable && (settledBody !== body || live.isFetching)}
            estimate={estimate}
            sessionNumber={text(till.session?.number)}
            locked={locked}
            online={online}
            payOffline={sellingOffline}
            problem={receipt ? t('Resolve the previous receipt before taking payment.') : problem}
            missing={missing}
            tiles={tiles}
            tile={tile}
            onTile={setTileChoice}
            cashReceived={cashReceived}
            onCashReceived={setCashReceived}
            onChange={change}
            onVoid={(target) =>
              setVoidDraft(target === 'cart' ? { kind: 'CART' } : { kind: 'LINE', line: target })
            }
            onReduce={(line, quantity) => {
              if (!online) setError(t('Reconnect to lower a quantity: every reduction is logged as a void.'));
              else setVoidDraft({ kind: 'QUANTITY', line, quantity });
            }}
            onCustomer={() => setSearchCustomers(true)}
            onReview={() => void reviewPayment()}
            details={cartDetails}
            onShift={() => updateParams({ panel: 'shift' })}
            onHelp={() => setHelp(true)}
          />
        </div>
      )}
      {active === 'open' && !ownCounter && !till.session && !till.register_recovery_pending && (
        <PosDialog
          title={t('Open register session')}
          submit={t('Open session')}
          disabled={!online}
          onClose={closeDialog}
          run={async (form, key) => {
            await request('/pos/sessions', { registerId, openingFloat: str(form, 'openingFloat') }, key);
            await refresh();
            showSale();
          }}
        >
          <label>
            {t('Opening cash')}{' '}
            <input name="openingFloat" type="number" min="0" step="0.01" defaultValue="0" required />
          </label>
        </PosDialog>
      )}
      {active === 'weight' && (
        <WeightSale registerId={registerId} online={online} onAdd={add} onClose={closeDialog} />
      )}
      {searchCustomers && (
        <Overlay
          title={t('Choose customer')}
          subtitle={bookAfterCustomer ? t('A pickup order needs a named customer') : undefined}
          onClose={() => {
            setSearchCustomers(false);
            setBookAfterCustomer(false);
          }}
        >
          <div className="pos-form">
            <label>
              {t('Search by name')}{' '}
              <input value={customerQuery} onChange={(e) => setCustomerQuery(e.target.value)} />
            </label>
            {!bookAfterCustomer && (
              <button
                className="button secondary"
                onClick={() => {
                  change({ ...cart, customerId: null, customerName: '' });
                  setSearchCustomers(false);
                }}
              >
                {t('Walk-in customer')}
              </button>
            )}
            {customers.isError && <p role="alert">{customers.error.message}</p>}
            <div className="pos-results">
              {customers.data?.items.map((customer) => (
                <button
                  key={customer.id}
                  className="pos-result"
                  onClick={() => {
                    const next = { ...cart, customerId: customer.id, customerName: text(customer.name) };
                    change(next);
                    setSearchCustomers(false);
                    if (bookAfterCustomer) {
                      setBookAfterCustomer(false);
                      void bookPickup(next);
                    }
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
        <VoidDialog
          draft={voidDraft}
          sessionId={sessionId}
          cartId={cart.cartId}
          registerId={registerId}
          amount={voidAmount(voidDraft)}
          limit={voidLimit(till.register)}
          onClose={() => setVoidDraft(null)}
          onDone={() => {
            change(
              voidDraft.kind === 'CART'
                ? emptyCart()
                : voidDraft.kind === 'LINE'
                  ? removeLine(cart, voidDraft.line.key)
                  : updateLine(cart, voidDraft.line.key, { quantity: voidDraft.quantity }),
            );
            void refresh();
          }}
        />
      )}
      {approval && (
        <OverrideDialog
          registerId={registerId}
          requirement={approval}
          onClose={() => {
            setApproval(null);
            setApprovalOnly(false);
          }}
          onGranted={(granted) => {
            const approvals = [...cart.approvals, granted];
            const next = { ...cart, approvals };
            setCart(next);
            saveCart(storageKey, next);
            const [remaining] = missingApprovals((quote ?? shownQuote)?.overrides ?? [], approvals);
            setApproval(null);
            if (approvalOnly) setApprovalOnly(false);
            else if (!remaining) setPaying(true);
          }}
        />
      )}
      {active === 'book' && quote && (
        <BookPickup
          initialKind={bookingKind}
          cart={cart}
          quote={quote}
          sessionId={sessionId}
          online={online}
          onClose={closeDialog}
          onBooked={(result) => {
            change(emptyCart());
            notify(
              result.advance_receipt
                ? t('Pickup {number} booked. Advance receipt {receipt}.', {
                    number: result.number,
                    receipt: result.advance_receipt,
                  })
                : t('Pickup {number} booked.', { number: result.number }),
            );
            void refresh();
          }}
        />
      )}
      {paying && !online && offlinePack && (
        <PayDialog
          total={offlineQuote(cart, offlinePack).total}
          methods={offlineMethods(offlinePack.methods)}
          named={false}
          storeCredit={null}
          online={false}
          offline
          pending={busy}
          error={error}
          onClose={() => setPaying(false)}
          onPay={(tenders: TenderDraft[]) => void completeOffline(tenders)}
        />
      )}
      {paying && quote && !offlinePack && (
        <PayDialog
          total={serverCents(collecting ? quote.balance_due : quote.total_amount)}
          methods={till.methods}
          preset={
            collecting
              ? undefined
              : payPreset(
                  tiles.find((t) => t.key === tile),
                  serverCents(quote.total_amount),
                  cashReceived,
                )
          }
          named={!!cart.customerId || !!collecting}
          storeCredit={quote.store_credit == null ? null : serverCents(quote.store_credit)}
          pickup={
            collecting
              ? {
                  number: collecting.number,
                  advance: serverCents(quote.pickup_advance),
                  bookedTotal: serverCents(collecting.quoted_total),
                  lines: quote.lines,
                  final: quote.pickup_final,
                }
              : undefined
          }
          online={online}
          pending={busy}
          error={error}
          transferMethods={transferMethods.data?.items}
          lankaqrSession={maySell ? sessionId : undefined}
          onClose={() => {
            setPaying(false);
            if (collecting) {
              setCollecting(null);
              setQuote(null);
            }
          }}
          onPay={(tenders: TenderDraft[]) => {
            const total = centsToDecimal(serverCents(quote.total_amount));
            // One attempt per payment: a second click while it is sent does nothing; a saved one keeps its key.
            const attempt = completionAttempt(inFlight.current, pending, () => ({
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
                ...(collecting?.selection
                  ? {
                      pickupLines: collecting.selection,
                      expectedVersion: collecting.version,
                    }
                  : {}),
              },
            }));
            if (attempt) void complete(attempt);
          }}
        />
      )}
      {receipt && (
        <ReceiptRecovery
          key={receipt.id}
          receipt={receipt}
          open={showReceipt}
          online={online}
          onClose={() => setShowReceipt(false)}
          onResolved={(message) => {
            setResolvedReceiptId(receipt.id);
            setLastReceipt(null);
            setShowReceipt(false);
            notify(message);
            void refresh();
          }}
        />
      )}
      {active === 'close' && maySell && (
        <CloseSession
          sessionId={sessionId}
          methods={till.methods}
          onClose={closeDialog}
          onDone={() => {
            void refresh();
            notify(t('Session count submitted. Open Shift history for the report.'));
          }}
        />
      )}
      {active === 'cash' && maySell && (
        <CashMovement
          sessionId={sessionId}
          registerId={registerId}
          registerName={till.register?.name}
          receiptWidth={till.register?.receipt_width}
          receiptLanguage={till.register?.receipt_language}
          limit={till.register?.cash_out_limit}
          noSaleApproval={noSaleNeedsApproval(till.register)}
          onClose={closeDialog}
          onDone={() => {
            void refresh();
            notify(t('Drawer activity recorded successfully.'));
          }}
        />
      )}
      {xReport && <XReport sessionId={sessionId} onClose={() => setXReport(false)} />}
      {help && <ShortcutHelp onClose={() => setHelp(false)} />}
      {!panel && active === 'parked' && (
        <ParkedSales
          parkNow={parkNow}
          till={till}
          sessionId={sessionId}
          registerId={registerId}
          cart={cart}
          onChange={change}
          onClose={closeDialog}
        />
      )}
    </>
  );
}

/** The X report of the cashier's open session (blind: no expected cash or tender totals before the count). */
function XReport({ sessionId, onClose }: { sessionId: string; onClose: () => void }) {
  const { t } = useLocale();
  const report = useQuery({
    queryKey: [POS, 'sessions', sessionId],
    queryFn: ({ signal }) =>
      request<SessionReport>(`/pos/sessions/${encodeURIComponent(sessionId)}`, undefined, undefined, {
        signal,
      }),
  });
  return (
    <Overlay wide title={t('X report')} onClose={onClose}>
      <div className="pos-pane-body">
        {report.isPending && <p role="status">{t('Loading report…')}</p>}
        {report.isError && <p role="alert">{report.error.message}</p>}
        {report.data && <SessionReportView report={report.data} />}
      </div>
      <div className="dialog-footer">
        <button className="button secondary" onClick={onClose}>
          {t('Done')}
        </button>
      </div>
    </Overlay>
  );
}
