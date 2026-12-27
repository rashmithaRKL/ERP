import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { request } from '../../../lib/api';
import { newRequestKey } from '../../../lib/idempotency';
import { centsToDecimal } from '../../accounting/cents';
import { cartBody, tenderBody } from '../cart';
import type { Cart, TenderDraft } from '../cart';
import { qs } from '../api';
import type { Receipt } from '../api';
import {
  PACK_REFRESH_MS,
  lastUsedNumber,
  needsBlock,
  nextOfflineNumber,
  offlineLookup,
  offlineReceipt,
  packAge,
  packProblem,
  remainingNumbers,
} from './core';
import type { OfflineBlock, OfflinePack, OfflineQuote, QueuedSale } from './core';
import { makeUnlock } from './pin';
import type { Unlock } from './pin';
import { deviceTillStore, tillKeys } from './store';
import type { OfflineOwner, OfflineTillStore } from './store';
import {
  connected,
  failureEvent,
  nextConnectivity,
  queuedSales,
  syncMessage,
  syncQueue,
  withTimeout,
} from './sync';
import type { Connectivity, ImportResult } from './sync';
import { useLocale } from '../../i18n/LocaleProvider';

const PROBE_MS = 15_000;
const TIMEOUT_MS = 10_000;

const browserOnline = () => (typeof navigator === 'undefined' ? true : navigator.onLine);

/** This browser's own id for receipt blocks (random, kept on the device). */
export async function deviceId(store: OfflineTillStore): Promise<string> {
  const saved = await store.get<string>(tillKeys.device);
  if (saved) return saved;
  const id =
    'till-' +
    newRequestKey()
      .replace(/[^A-Za-z0-9]/g, '')
      .slice(0, 24);
  await store.put(tillKeys.device, id);
  return id;
}

type Options = {
  owner: OfflineOwner;
  registerId: string;
  /** The caller's own open shift on the register ('' when none). */
  sessionId: string;
  /** Downloads the pack and syncs only while the caller may sell here. */
  enabled: boolean;
  onMessage?: (message: string) => void;
  store?: OfflineTillStore;
  /** Opened without a sign-in (the offline start): sells from the saved pack and never calls the server. */
  standalone?: boolean;
};

/**
 * V123: the offline till of one register for the signed-in cashier. Keeps the offline pack fresh while online (on
 * opening, every five minutes and after each sync), reserves receipt numbers before they run out, switches to offline
 * selling when the browser goes offline or the server stops answering, and sends the waiting sales in order once it
 * answers again.
 */
export function useOfflineTill({
  owner,
  registerId,
  sessionId,
  enabled,
  onMessage,
  store: given,
  standalone = false,
}: Options) {
  const { t } = useLocale();
  const store = useMemo(() => given ?? deviceTillStore(), [given]);
  const [pack, setPack] = useState<OfflinePack | null>(null);
  const [counter, setCounter] = useState(0);
  const [queue, setQueue] = useState<QueuedSale[]>([]);
  const [net, setNet] = useState<Connectivity>({ browserOnline: browserOnline(), serverReachable: true });
  const [now, setNow] = useState(() => Date.now());
  const [syncing, setSyncing] = useState(false);
  const [unlockSet, setUnlockSet] = useState(false);
  const busy = useRef(false);
  const device = useRef('');
  const netRef = useRef(net);
  netRef.current = net;
  const message = useRef(onMessage);
  message.current = onMessage;
  const tenantId = owner.tenantId;
  const userId = owner.userId;

  const load = useCallback(async () => {
    const who = { tenantId, userId };
    const [savedPack, savedCounter, waiting] = await Promise.all([
      store.get<OfflinePack>(tillKeys.pack(who, registerId)),
      store.get<{ blockId: string; lastUsed: number }>(tillKeys.counter(who, registerId)),
      queuedSales(store, who, registerId),
    ]);
    setPack(savedPack ?? null);
    setCounter(savedCounter && savedPack?.block?.id === savedCounter.blockId ? savedCounter.lastUsed : 0);
    setQueue(waiting);
    const unlock = await store.get<Unlock>(tillKeys.unlock(who));
    setUnlockSet(unlock?.registerId === registerId);
    return { savedPack, waiting };
  }, [store, tenantId, userId, registerId]);

  /**
   * A request failed: unreachable when it got no answer, reachable again when the server answered (even a 4xx); a
   * shop server answering for its unreachable cloud (V126) keeps the till selling offline through it.
   */
  const fail = useCallback((error: unknown) => {
    setNet((s) => nextConnectivity(s, failureEvent(error)));
  }, []);

  /** Downloads the pack (reserving a block first when needed) and reports the queue. */
  const refresh = useCallback(async () => {
    if (!enabled || !sessionId || busy.current || !browserOnline()) return;
    busy.current = true;
    const who = { tenantId, userId };
    try {
      device.current ||= await deviceId(store);
      const get = () =>
        withTimeout(
          request<Omit<OfflinePack, 'saved_at'>>(
            '/pos/offline/pack' + qs({ registerId, deviceId: device.current }),
          ),
          TIMEOUT_MS,
        );
      let fresh = await get();
      // V126: a shop server answered for its unreachable cloud: sell offline, through it.
      const viaShop = !!fresh.shop_server && fresh.shop_server.cloud !== 'ONLINE';
      setNet((s) => nextConnectivity(s, viaShop ? 'shop' : 'reached'));
      const savedCounter = await store.get<{ blockId: string; lastUsed: number }>(
        tillKeys.counter(who, registerId),
      );
      const used = (block: OfflineBlock) =>
        lastUsedNumber(block, savedCounter?.blockId === block.id ? savedCounter.lastUsed : 0);
      if (needsBlock(fresh.block, fresh.block ? used(fresh.block) : 0)) {
        const waiting = await queuedSales(store, who, registerId);
        // A device with sales still waiting keeps its block until they are sent (their numbers stay its own).
        if (!fresh.block || !waiting.length || remainingNumbers(fresh.block, used(fresh.block)) === 0) {
          await request('/pos/offline/blocks', { registerId, deviceId: device.current });
          fresh = await get();
        }
      }
      const next: OfflinePack = { ...fresh, saved_at: new Date().toISOString() };
      await store.put(tillKeys.pack(who, registerId), next);
      setPack(next);
      // The offline unlock code lasts as long as the pack it opens.
      const unlock = await store.get<Unlock>(tillKeys.unlock(who));
      if (unlock?.registerId === registerId)
        await store.put(tillKeys.unlock(who), { ...unlock, expiresAt: next.expires_at });
      if (next.block) {
        const lastUsed = used(next.block);
        await store.put(tillKeys.counter(who, registerId), { blockId: next.block.id, lastUsed });
        setCounter(lastUsed);
        const waiting = await queuedSales(store, who, registerId);
        await request('/pos/offline/status', {
          registerId,
          deviceId: device.current,
          blockId: next.block.id,
          lastUsedNo: lastUsed >= next.block.first_no ? lastUsed : null,
          queued: waiting.length,
        }).catch(() => undefined);
      }
    } catch (error) {
      fail(error);
    } finally {
      busy.current = false;
    }
  }, [enabled, sessionId, store, tenantId, userId, registerId, fail]);

  /**
   * Sends the waiting sales, then refreshes the pack. Runs without an open shift too: a sale taken offline syncs
   * even after its shift was closed (the server holds it for a manager).
   */
  const sync = useCallback(async () => {
    const who = { tenantId, userId };
    const waiting = await queuedSales(store, who, registerId);
    if (!busy.current && browserOnline() && waiting.some((s) => s.state === 'queued')) {
      busy.current = true;
      setSyncing(true);
      try {
        const summary = await syncQueue(store, who, registerId, (sale) =>
          withTimeout(request<ImportResult>('/pos/offline/sales', sale.body, sale.key), 30_000),
        );
        // Sales a shop server took (V126) say nothing about its cloud: the pack refresh below decides.
        if (summary.stopped || !summary.handed)
          setNet((s) => nextConnectivity(s, summary.stopped ? 'fail' : 'reached'));
        const text = syncMessage(summary, t);
        if (text) message.current?.(text);
      } finally {
        busy.current = false;
        setSyncing(false);
        setQueue(await queuedSales(store, who, registerId));
      }
    }
    await refresh();
  }, [store, tenantId, userId, registerId, refresh, t]);

  useEffect(() => {
    void load();
  }, [load]);

  useEffect(() => {
    const on = () => setNet((s) => nextConnectivity(s, 'online'));
    const off = () => setNet((s) => nextConnectivity(s, 'offline'));
    window.addEventListener('online', on);
    window.addEventListener('offline', off);
    const tick = window.setInterval(() => setNow(Date.now()), 30_000);
    return () => {
      window.removeEventListener('online', on);
      window.removeEventListener('offline', off);
      window.clearInterval(tick);
    };
  }, []);

  const isConnected = !standalone && connected(net);
  const waitingCount = queue.filter((s) => s.state === 'queued').length;
  const hasWaiting = waitingCount > 0;
  // Connected: send what waits and refresh the pack, now and every few minutes. The browser has a network but the
  // server stopped answering: probe it every 15 seconds (with the pack, or the waiting sales; with neither there is
  // nothing offline to protect, so the browser's own state counts again).
  useEffect(() => {
    if (!net.browserOnline || standalone) return;
    const tick = () => {
      if (isConnected) void sync();
      // V126: the shop server answers: hand it the waiting sales (the sync refreshes the pack after).
      else if (net.shop && hasWaiting) void sync();
      else if (enabled) void refresh();
      else if (hasWaiting) void sync();
      else setNet((s) => nextConnectivity(s, 'reached'));
    };
    tick();
    const timer = window.setInterval(tick, isConnected ? PACK_REFRESH_MS : PROBE_MS);
    return () => window.clearInterval(timer);
  }, [enabled, isConnected, net.browserOnline, net.shop, sessionId, hasWaiting, standalone, refresh, sync]);

  const problem =
    enabled || standalone
      ? packProblem(pack, sessionId, pack?.block ? lastUsedNumber(pack.block, counter) : 0, now, t)
      : '';

  /** Saves one offline sale on the device and returns its receipt (printed at once by the till). */
  const sell = useCallback(
    async (
      cart: Cart,
      tenders: TenderDraft[],
      quote: OfflineQuote,
    ): Promise<{ receipt: Receipt; number: string }> => {
      const who = { tenantId, userId };
      const current = await store.get<OfflinePack>(tillKeys.pack(who, registerId));
      const saved = await store.get<{ blockId: string; lastUsed: number }>(tillKeys.counter(who, registerId));
      if (!current?.block) throw new Error(t('No offline receipt numbers are reserved for this till.'));
      const used = lastUsedNumber(current.block, saved?.blockId === current.block.id ? saved.lastUsed : 0);
      const next = nextOfflineNumber(current.block, used);
      if (!next) throw new Error(t('This till has used all its offline receipt numbers. Reconnect to sync.'));
      const soldAt = new Date().toISOString();
      device.current ||= await deviceId(store);
      const key = newRequestKey();
      const units = cart.lines.flatMap((l) =>
        (l.serials ?? []).map((serial) => ({ itemId: l.itemId, serial })),
      );
      // V126: through a shop server, its unit codes are claimed for this sale first, so no other till of the shop can
      // sell the same unit. Only that refusal (409, another till has it) stops the sale; anything else falls back to
      // this device alone, as without a shop server.
      if (units.length && netRef.current.shop) {
        try {
          await withTimeout(
            request('/pos/offline/claims', { key, registerId, deviceId: device.current, units }),
            TIMEOUT_MS,
          );
        } catch (error) {
          if ((error as { status?: number } | null)?.status === 409) throw error;
        }
      }
      const sale: QueuedSale = {
        key,
        offlineNo: next.no,
        number: next.number,
        total: centsToDecimal(quote.total),
        soldAt,
        state: 'queued',
        body: {
          registerId,
          sessionId,
          blockId: current.block.id,
          deviceId: device.current,
          offlineNo: next.no,
          number: next.number,
          soldAt,
          packVersion: current.version,
          // V128: the cart as priced, with any markdown folded into the line discount.
          cart: cartBody(quote.cart ?? cart),
          packPrices: quote.lines.map((l) => l.price),
          tenders: tenderBody(tenders),
          expectedTotal: centsToDecimal(quote.total),
        },
        receipt: offlineReceipt(current, cart, quote, tenders, next.number, soldAt),
      };
      // The counter moves first: a crash after it leaves a gap the block explains, never a reused number.
      await store.put(tillKeys.counter(who, registerId), { blockId: current.block.id, lastUsed: next.no });
      await store.put(tillKeys.sale(who, registerId, next.no), sale);
      if (units.length) {
        const sold = (await store.get<string[]>(tillKeys.soldUnits(who, registerId))) ?? [];
        await store.put(tillKeys.soldUnits(who, registerId), [...sold, ...units.map((u) => u.serial)]);
      }
      setCounter(next.no);
      setQueue(await queuedSales(store, who, registerId));
      // V126: hand the sale to the shop server at once (it keeps it safe if this device is lost).
      if (netRef.current.shop) void sync();
      return { receipt: sale.receipt, number: next.number };
    },
    [store, tenantId, userId, registerId, sessionId, sync, t],
  );

  /** Keeps a salted hash of the cashier's offline unlock code on this device (the server never sees it). */
  const saveUnlock = useCallback(
    async (pin: string, names: { name: string; tenantName: string }) => {
      const current = await store.get<OfflinePack>(tillKeys.pack({ tenantId, userId }, registerId));
      if (!current) throw new Error(t('The offline pack is not downloaded yet. Try again in a moment.'));
      const unlock = await makeUnlock(pin, {
        ...names,
        tenantId,
        userId,
        registerId,
        expiresAt: current.expires_at,
      });
      await store.put(tillKeys.unlock({ tenantId, userId }), unlock);
      setUnlockSet(true);
    },
    [store, tenantId, userId, registerId, t],
  );

  const lookup = useCallback(
    async (code: string) => {
      if (!pack) return { problem: t('This till has no offline catalogue yet.'), status: 404 };
      const sold = (await store.get<string[]>(tillKeys.soldUnits({ tenantId, userId }, registerId))) ?? [];
      return offlineLookup(pack, code, sold, t);
    },
    [pack, store, tenantId, userId, registerId, t],
  );

  return {
    /** The server answers: sell online as usual. */
    connected: isConnected,
    /** V126: selling offline through a shop server (its name and queue, from its pack), or null. */
    shopServer: !isConnected && net.shop ? (pack?.shop_server ?? null) : null,
    /** Offline, and this device can sell from its pack. */
    ready: !isConnected && (enabled || standalone) && !problem,
    problem,
    pack,
    age: packAge(pack?.saved_at, now, t),
    remaining: pack?.block ? remainingNumbers(pack.block, lastUsedNumber(pack.block, counter)) : 0,
    queued: waitingCount,
    rejected: queue.filter((s) => s.state === 'rejected'),
    syncing,
    unlockSet,
    saveUnlock,
    markUnreachable: fail,
    syncNow: sync,
    sell,
    lookup,
  };
}

export type OfflineTill = ReturnType<typeof useOfflineTill>;
