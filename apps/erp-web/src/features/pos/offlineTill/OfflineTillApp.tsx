import { useEffect, useMemo, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LockKeyhole, Search, WifiOff } from 'lucide-react';
import type { Row } from '../../../lib/api';
import { text } from '../../../lib/format';
import { toCents } from '../../accounting/cents';
import { printReceipt } from '../printer/printing';
import { addToCart, emptyCart } from '../cart';
import type { Cart, TenderDraft } from '../cart';
import { posCents } from '../money';
import { PayDialog } from '../PayDialog';
import { receiptHtml } from '../receipt';
import { toEntry } from '../sale';
import { splitQuantity } from '../scanner';
import { addUnitToCart } from '../../serials/tillUnits';
import {
  OFFLINE_BLOCKED,
  offlineCartProblem,
  offlineMethods,
  offlineQuote,
  offlineTenderProblem,
  searchPack,
} from './core';
import type { OfflinePack } from './core';
import { checkUnlock, UNLOCK_ATTEMPTS, unlockSupported } from './pin';
import type { Unlock } from './pin';
import { deviceTillStore, tillKeys } from './store';
import type { OfflineTillStore } from './store';
import { useOfflineTill } from './useOfflineTill';
import './offlineTill.css';
import { useLocale } from '../../i18n/LocaleProvider';

/** The cashiers with an offline unlock code on this device (the offline start offers it only when there is one). */
export async function offlineCashiers(store: OfflineTillStore = deviceTillStore()): Promise<Unlock[]> {
  return store.list<Unlock>(tillKeys.unlocks);
}

/**
 * V123: the till opened without a connection. The app could not reach the server at start, so there is no sign-in:
 * the cashier unlocks this device's offline till with their unlock code (checked against the salted hash kept here),
 * sells cash and card from the saved pack, and signs in once the connection is back so the sales sync.
 */
export default function OfflineTillApp({ onExit }: { onExit: () => void }) {
  const { t } = useLocale();
  const store = useMemo(() => deviceTillStore(), []);
  const [cashiers, setCashiers] = useState<Unlock[] | null>(null);
  const [chosen, setChosen] = useState<Unlock | null>(null);
  const [open, setOpen] = useState<{ unlock: Unlock; pack: OfflinePack } | null>(null);
  const [error, setError] = useState('');
  const [checking, setChecking] = useState(false);

  useEffect(() => {
    void offlineCashiers(store).then((list) => {
      setCashiers(list);
      if (list.length === 1) setChosen(list[0]);
    });
  }, [store]);

  async function unlock(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!chosen) return;
    const pin = String(new FormData(event.currentTarget).get('pin') ?? '');
    const owner = { tenantId: chosen.tenantId, userId: chosen.userId };
    setChecking(true);
    setError('');
    try {
      const stored = (await store.get<Unlock>(tillKeys.unlock(owner))) ?? chosen;
      const checked = await checkUnlock(stored, pin);
      await store.put(tillKeys.unlock(owner), checked.unlock);
      setChosen(checked.unlock);
      if (checked.result === 'ok') {
        const pack = await store.get<OfflinePack>(tillKeys.pack(owner, checked.unlock.registerId));
        if (!pack) setError(t('This device has no offline catalogue for the till. Sign in online first.'));
        else setOpen({ unlock: checked.unlock, pack });
      } else if (checked.result === 'wrong')
        setError(
          t('Wrong code. {count} tries left before the till locks.', {
            count: UNLOCK_ATTEMPTS - checked.unlock.failures,
          }),
        );
      else if (checked.result === 'locked')
        setError(
          t(
            'Too many wrong codes: the offline till is locked on this device. Sign in online to set a new code.',
          ),
        );
      else
        setError(
          t('The offline till expired (its prices are more than a day old). Sign in online to refresh it.'),
        );
    } finally {
      setChecking(false);
    }
  }

  if (open) return <OfflineCounter {...open} store={store} onLock={() => setOpen(null)} onExit={onExit} />;
  return (
    <main className="boot offline-start">
      <LockKeyhole size={32} />
      <h2>{t('Offline till')}</h2>
      {!unlockSupported() && (
        <p>{t('This browser can open the offline till only over HTTPS or on localhost.')}</p>
      )}
      {cashiers === null && <p>{t('Looking for an offline till on this device…')}</p>}
      {cashiers?.length === 0 && (
        <p>{t('No offline till is set up on this device. Sign in online to set one up.')}</p>
      )}
      {cashiers && cashiers.length > 1 && (
        <div className="offline-start-cashiers" role="group" aria-label={t('Cashier')}>
          {cashiers.map((c) => (
            <button
              key={c.tenantId + c.userId}
              type="button"
              className={`button ${chosen?.userId === c.userId && chosen.tenantId === c.tenantId ? 'primary' : 'secondary'}`}
              onClick={() => setChosen(c)}
            >
              {c.name} · {c.tenantName}
            </button>
          ))}
        </div>
      )}
      {chosen && (
        <form className="offline-start-form" onSubmit={(event) => void unlock(event)}>
          <p>
            {chosen.name} · {chosen.tenantName}
          </p>
          <label>
            {t('Offline unlock code')}{' '}
            <input
              name="pin"
              type="password"
              inputMode="numeric"
              autoComplete="off"
              autoFocus
              required
              disabled={checking}
            />
          </label>
          <button type="submit" className="button primary" disabled={checking || !unlockSupported()}>
            {checking ? t('Checking…') : t('Open the offline till')}
          </button>
        </form>
      )}
      {error && (
        <p className="offline-start-error" role="alert">
          {error}
        </p>
      )}
      <button type="button" className="button secondary" onClick={onExit}>
        {t('Back')}
      </button>
    </main>
  );
}

function OfflineCounter({
  unlock,
  pack,
  store,
  onLock,
  onExit,
}: {
  unlock: Unlock;
  pack: OfflinePack;
  store: OfflineTillStore;
  onLock: () => void;
  onExit: () => void;
}) {
  const { t } = useLocale();
  const [cart, setCartState] = useState<Cart>(emptyCart);
  // Scans resolve asynchronously: each one adds to the latest cart, not the one its render saw.
  const cartRef = useRef(cart);
  const setCart = (next: Cart) => {
    cartRef.current = next;
    setCartState(next);
  };
  const [query, setQuery] = useState('');
  const [paying, setPaying] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [back, setBack] = useState(() => navigator.onLine);
  const till = useOfflineTill({
    owner: { tenantId: unlock.tenantId, userId: unlock.userId },
    registerId: unlock.registerId,
    sessionId: text(pack.session?.id),
    enabled: false,
    standalone: true,
    store,
  });
  const current = till.pack ?? pack;
  const quote = offlineQuote(cart, current, new Date(), t);
  const results = query.trim() ? searchPack(current.items, splitQuantity(query).rest, 24) : [];

  useEffect(() => {
    const on = () => setBack(true);
    const off = () => setBack(false);
    window.addEventListener('online', on);
    window.addEventListener('offline', off);
    return () => {
      window.removeEventListener('online', on);
      window.removeEventListener('offline', off);
    };
  }, []);

  function add(row: Row, unitSerial?: string, quantity?: string | null) {
    setError('');
    const entry = toEntry(row);
    if (entry.openPrice)
      return setError(t('{item} has an open price: sell it on the full till.', { item: entry.description }));
    if (unitSerial) {
      const added = addUnitToCart(cartRef.current, entry, unitSerial);
      if (added.problem) return setError(added.problem);
      return setCart(added.cart);
    }
    if (entry.serialTracked)
      return setError(
        t('Scan the code on the {item} itself (each one sells once).', { item: entry.description }),
      );
    setCart(addToCart(cartRef.current, entry, quantity ?? '1'));
  }

  async function scan(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const { quantity, rest } = splitQuantity(query);
    if (!rest) return;
    // Cleared at once: the next scan may arrive before this lookup answers.
    const only = results.length === 1 ? results[0] : null;
    setQuery('');
    const found = await till.lookup(rest);
    if ('problem' in found) {
      if (only) add(only, undefined, quantity);
      else setError(found.problem);
    } else add(found.row, found.unitSerial, quantity);
  }

  async function pay(tenders: TenderDraft[]) {
    const reason =
      offlineCartProblem(cart, current, new Date(), t) || offlineTenderProblem(tenders, t) || quote.problem;
    if (reason) return setError(reason);
    setBusy(true);
    try {
      const sold = await till.sell(cart, tenders, quote);
      setCart(emptyCart());
      setPaying(false);
      setNotice(
        t('Offline sale {number} saved on this device. It syncs after you sign in online.', {
          number: sold.number,
        }),
      );
      try {
        await printReceipt(receiptHtml(sold.receipt));
      } catch {
        // The sale is saved; a copy prints from Receipts once it has synced.
      }
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="offline-counter">
      <header>
        <div>
          <h1>
            <WifiOff size={20} aria-hidden="true" /> {t('Offline till')} · {text(current.register.name)}
          </h1>
          <p role="status">
            {unlock.name} · {till.age} ·{' '}
            {t('{count} offline receipt numbers left', { count: till.remaining })} ·{' '}
            {t('{count} waiting to sync', { count: till.queued })}
          </p>
        </div>
        <button type="button" className="button secondary" onClick={onLock}>
          {t('Lock')}
        </button>
      </header>
      {back && (
        <p className="offline-counter-back" role="status">
          {t('The network is back.')}{' '}
          <button type="button" className="button primary" onClick={onExit} disabled={busy}>
            {till.queued ? t('Sign in to sync {count} sales', { count: till.queued }) : t('Sign in to sync')}
          </button>
        </p>
      )}
      {till.problem && (
        <p className="offline-start-error" role="alert">
          {till.problem}
        </p>
      )}
      {notice && <p role="status">{notice}</p>}
      {error && (
        <p className="offline-start-error" role="alert">
          {error}
        </p>
      )}
      <form className="offline-counter-search" onSubmit={(event) => void scan(event)}>
        <Search size={18} aria-hidden="true" />
        <input
          aria-label={t('Scan or search')}
          placeholder={t('Scan a barcode or type a name (3*code for three)')}
          value={query}
          onChange={(event) => setQuery(event.target.value)}
          autoFocus
          disabled={busy || !till.ready}
        />
      </form>
      {results.length > 0 && (
        <ul className="offline-counter-results">
          {results.map((row) => (
            <li key={text(row.item_id) + text(row.unit)}>
              <button
                type="button"
                onClick={() => {
                  add(row, undefined, splitQuantity(query).quantity);
                  setQuery('');
                }}
              >
                <span>{text(row.name)}</span>
                <span>{posCents(toCents(text(row.unit_price)) ?? 0n)}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <section className="offline-counter-cart" aria-label={t('Current sale')}>
        {cart.lines.length === 0 && <p>{t('Scan or search to add an item.')}</p>}
        {cart.lines.map((line, index) => (
          <div key={index} className="offline-counter-line">
            <span>
              {line.quantity} × {line.description}
              {line.serials?.length ? ` (${line.serials.join(', ')})` : ''}
              {quote.markdowns?.[index] && <small> · {quote.markdowns[index]?.label}</small>}
            </span>
            <span>
              {quote.lines[index] ? posCents(quote.lines[index].amount + quote.lines[index].tax) : ''}
            </span>
          </div>
        ))}
        <div className="offline-counter-total">
          <strong>{t('Total')}</strong>
          <strong>{posCents(quote.total)}</strong>
        </div>
        <button
          type="button"
          className="button primary"
          disabled={busy || !till.ready || cart.lines.length === 0}
          onClick={() => {
            const reason = offlineCartProblem(cart, current, new Date(), t) || quote.problem;
            if (reason) setError(reason);
            else setPaying(true);
          }}
        >
          Pay {posCents(quote.total)}
        </button>
        <p className="offline-counter-note">
          {t(
            'Offline: cash, or card on the terminal with its approval code. Lines cannot be removed offline (removals are logged as voids online).',
          )}
        </p>
      </section>
      <details className="offline-counter-blocked">
        <summary>{t('What waits for the connection')}</summary>
        <ul>
          {OFFLINE_BLOCKED.map((b) => (
            <li key={b.action}>
              <strong>{t(b.action)}</strong>: {t(b.reason)}
            </li>
          ))}
        </ul>
      </details>
      {paying && (
        <PayDialog
          total={quote.total}
          methods={offlineMethods(current.methods)}
          named={false}
          storeCredit={null}
          online={false}
          offline
          pending={busy}
          error={error}
          onClose={() => setPaying(false)}
          onPay={(tenders) => void pay(tenders)}
        />
      )}
    </main>
  );
}
