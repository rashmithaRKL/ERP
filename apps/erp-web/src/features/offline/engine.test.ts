import { describe, expect, it, vi } from 'vitest';
import { OfflineQueueEngine } from './engine';
import { QueueInputError, QueueStorageError } from './store';
import type { QueueJob, QueueOwner, QueueStore } from './store';

const owner = { tenantId: 'tenant-1', userId: 'user-1' };
const anotherOwner = { tenantId: 'tenant-1', userId: 'user-2' };
const path = '/operations/operation-1/report';
const command = (key: string) => ({ path, body: { goodQty: 2 }, label: 'Operation report', key });
const sameOwner = (a: QueueOwner, b: QueueOwner) => a.tenantId === b.tenantId && a.userId === b.userId;
const httpError = (status: number) => Object.assign(new Error('Server error'), { status });

function memoryStore(): QueueStore {
  const rows: QueueJob[] = [];
  let nextId = 1;
  const find = (owner: QueueOwner, id: number) =>
    rows.findIndex((row) => sameOwner(row.owner, owner) && row.id === id);
  return {
    async put(input) {
      const existing = rows.find((row) => sameOwner(row.owner, input.owner) && row.key === input.key);
      if (existing) {
        if (existing.path !== input.path || existing.body !== input.body)
          throw new QueueInputError('Key already used.');
        return existing;
      }
      const row: QueueJob = { ...input, id: nextId++, state: 'pending' };
      rows.push(row);
      return row;
    },
    async list(owner) {
      return rows.filter((row) => sameOwner(row.owner, owner));
    },
    async claimNext(owner, lease, now) {
      const index = rows.findIndex((row) => sameOwner(row.owner, owner));
      const head = rows[index];
      if (!head || head.state === 'blocked' || (head.lease && head.lease.until > now)) return null;
      const claimed = { ...head, lease };
      rows[index] = claimed;
      return claimed;
    },
    async settle(owner, id, token, outcome) {
      const index = find(owner, id);
      const row = rows[index];
      if (!row || row.lease?.token !== token) return false;
      if (outcome.state === 'done') rows.splice(index, 1);
      else rows[index] = { ...row, state: outcome.state, failure: outcome.failure, lease: undefined };
      return true;
    },
    async retry(owner, id) {
      const index = find(owner, id);
      const row = rows[index];
      if (row?.state !== 'blocked') return false;
      rows[index] = { ...row, state: 'pending', failure: undefined };
      return true;
    },
    async discard(owner, id, now) {
      const index = find(owner, id);
      const row = rows[index];
      if (!row || (row.lease && row.lease.until > now)) return false;
      rows.splice(index, 1);
      return true;
    },
  };
}

function setup(store = memoryStore(), account = owner) {
  let online = true;
  let now = 100_000;
  let nextKey = 1;
  const verify = vi
    .fn<(account: QueueOwner, signal: AbortSignal) => Promise<void>>()
    .mockResolvedValue(undefined);
  const send = vi
    .fn<(job: QueueJob, signal: AbortSignal) => Promise<unknown>>()
    .mockResolvedValue({ accepted: true });
  const delivered = vi.fn();
  const queue = new OfflineQueueEngine(account, {
    store,
    isQueueablePath: (url) => url === path,
    verifyQueueSession: verify,
    sendQueuedWrite: send,
    isOnline: () => online,
    now: () => now,
    makeKey: () => `test-${nextKey++}`,
  });
  const start = () => queue.start({ onDelivered: delivered });
  start();
  return {
    queue,
    store,
    verify,
    send,
    delivered,
    start,
    setOnline: (value: boolean) => (online = value),
    elapse: (millis: number) => (now += millis),
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

describe('offline queue replay', () => {
  it('persists the exact body and key before an online send and reports acceptance', async () => {
    const { queue, store, send, delivered } = setup();
    send.mockImplementationOnce(async (job) => {
      expect(await store.list(owner)).toEqual([job]);
      expect(job).toMatchObject({ key: 'first', body: '{"goodQty":2}', owner });
      return { reportId: 'report-1' };
    });
    expect(await queue.submit(command('first'))).toEqual({ kind: 'sent', value: { reportId: 'report-1' } });
    await queue.sync();
    expect(queue.getSnapshot()).toEqual({ mode: 'ready', entries: [] });
    expect(delivered).toHaveBeenCalledTimes(1);
  });

  it.each([502, 503, 504, undefined])(
    'replays a lost response (%s) with the same body and key',
    async (status) => {
      const { queue, store, send, elapse, delivered } = setup();
      send.mockRejectedValueOnce(status ? httpError(status) : new TypeError('Network disconnected'));
      expect(await queue.submit(command('lost'))).toEqual({ kind: 'queued' });
      expect(queue.getSnapshot().mode).toBe('offline');
      expect((await store.list(owner))[0]).toMatchObject({ state: 'pending', key: 'lost' });
      expect(delivered).not.toHaveBeenCalled();
      await queue.sync();
      expect(send).toHaveBeenCalledTimes(1);
      elapse(10_000);
      await queue.sync();
      expect(send.mock.calls.map(([job]) => [job.key, job.body])).toEqual([
        ['lost', '{"goodQty":2}'],
        ['lost', '{"goodQty":2}'],
      ]);
      expect(delivered).toHaveBeenCalledTimes(1);
    },
  );

  it.each([
    [400, 'validation'],
    [403, 'permission'],
    [409, 'conflict'],
  ])('parks a terminal %s FIFO head until explicitly retried', async (status, failure) => {
    const { queue, send, store } = setup();
    send.mockRejectedValueOnce(httpError(status));
    expect(await queue.submit(command('head'))).toEqual({ kind: 'queued' });
    expect(await queue.submit(command('later'))).toEqual({ kind: 'queued' });
    const [head, later] = await store.list(owner);
    expect(head).toMatchObject({ state: 'blocked', failure });
    expect(later.state).toBe('pending');
    expect(queue.getSnapshot().mode).toBe('blocked');
    await queue.sync(true);
    expect(send.mock.calls.map(([job]) => job.key)).toEqual(['head']);
    await queue.retry(head.id);
    await queue.sync();
    expect(send.mock.calls.map(([job]) => job.key)).toEqual(['head', 'head', 'later']);
    expect(queue.getSnapshot()).toEqual({ mode: 'ready', entries: [] });
  });

  it('advances the FIFO when a blocked head is discarded', async () => {
    const { queue, send, store } = setup();
    send.mockRejectedValueOnce(httpError(409));
    await queue.submit(command('head'));
    await queue.submit(command('later'));
    await queue.discard((await store.list(owner))[0].id);
    await queue.sync();
    expect(send.mock.calls.map(([job]) => job.key)).toEqual(['head', 'later']);
  });

  it('holds commands on a live identity mismatch without sending them', async () => {
    const { queue, send, verify } = setup();
    verify.mockRejectedValueOnce(
      Object.assign(new Error('Session belongs to another user'), { kind: 'sign-in' }),
    );
    expect(await queue.submit(command('old-owner'))).toEqual({ kind: 'queued' });
    expect(queue.getSnapshot()).toMatchObject({ mode: 'sign-in', entries: [{ state: 'pending' }] });
    expect(send).not.toHaveBeenCalled();
    await queue.sync(true);
    expect(send.mock.calls[0][0].owner).toEqual(owner);
  });

  it('aborts a stale verification and lets only the current owner send', async () => {
    const first = setup();
    const next = setup(first.store, anotherOwner);
    const check = deferred<void>();
    const verifying = deferred<AbortSignal>();
    first.verify.mockImplementationOnce(async (_owner, signal) => {
      verifying.resolve(signal);
      return check.promise;
    });

    const submitted = first.queue.submit(command('same-key'));
    const signal = await verifying.promise;
    first.queue.stop();
    expect(signal.aborted).toBe(true);
    expect(await submitted).toEqual({ kind: 'queued' });
    expect(await next.queue.submit(command('same-key'))).toMatchObject({ kind: 'sent' });
    await next.queue.sync();
    check.resolve(undefined);
    expect(first.send).not.toHaveBeenCalled();
    expect(next.send.mock.calls[0][0].owner).toEqual(anotherOwner);
    expect(await first.store.list(owner)).toMatchObject([{ key: 'same-key', state: 'pending' }]);
    expect(await first.store.list(anotherOwner)).toEqual([]);

    first.start();
    await first.queue.sync();
    expect(first.send.mock.calls[0][0].owner).toEqual(owner);
  });

  it('keeps a saved write through sign-out and replays it only for the account that saved it (MB-1f)', async () => {
    const first = setup();
    first.setOnline(false);
    expect(await first.queue.submit(command('saved-offline'))).toEqual({ kind: 'queued' });
    first.queue.stop();

    // Another account signs in on the same browser: it neither sees nor sends the earlier write.
    const next = setup(first.store, anotherOwner);
    await next.queue.sync();
    expect(next.queue.getSnapshot().entries).toEqual([]);
    expect(next.send).not.toHaveBeenCalled();
    expect(next.verify).not.toHaveBeenCalled();
    next.queue.stop();
    expect(await first.store.list(owner)).toMatchObject([{ key: 'saved-offline', state: 'pending' }]);
    expect(first.send).not.toHaveBeenCalled();

    // The original account signs in again: the write goes out once, under its own identity.
    first.setOnline(true);
    first.start();
    await first.queue.sync();
    expect(first.send).toHaveBeenCalledTimes(1);
    expect(first.send.mock.calls[0][0]).toMatchObject({ key: 'saved-offline', owner });
    expect(await first.store.list(owner)).toEqual([]);
  });

  it('aborts an outstanding POST on session end and preserves the ambiguous write', async () => {
    const { queue, send, store, delivered } = setup();
    const sending = deferred<AbortSignal>();
    const response = deferred<unknown>();
    send.mockImplementationOnce((_job, signal) => {
      sending.resolve(signal);
      return response.promise;
    });
    const result = queue.submit(command('session-ended'));
    const signal = await sending.promise;
    queue.stop();
    expect(signal.aborted).toBe(true);
    expect(await result).toEqual({ kind: 'queued' });
    response.resolve({ accepted: true });
    expect(delivered).not.toHaveBeenCalled();
    expect(await store.list(owner)).toMatchObject([{ key: 'session-ended', state: 'pending' }]);
  });

  it('uses the lease to avoid concurrent sends and resumes an expired lease', async () => {
    const first = setup();
    const second = setup(first.store);
    const pending = deferred<unknown>();
    const sending = deferred<void>();
    first.send.mockImplementationOnce(() => {
      sending.resolve(undefined);
      return pending.promise;
    });
    const sendingNow = first.queue.submit(command('leased'));
    await sending.promise;
    await second.queue.sync(true);
    expect(second.queue.getSnapshot().mode).toBe('syncing');
    expect(second.send).not.toHaveBeenCalled();

    pending.resolve({ accepted: true });
    await sendingNow;
    await first.queue.sync();
    const old = await first.store.put({ ...command('expired'), owner, body: '{}', createdAt: 100_000 });
    await first.store.claimNext(owner, { token: 'old-lease', until: 100_001 }, 100_000);
    second.elapse(2);
    await second.queue.sync();
    expect(second.send.mock.calls[0][0]).toMatchObject({ id: old.id, key: old.key });
    expect(await first.store.list(owner)).toEqual([]);
  });

  it('times out a hung write and keeps its original key pending', async () => {
    vi.useFakeTimers();
    try {
      const { queue, send, store } = setup();
      const sending = deferred<AbortSignal>();
      send.mockImplementationOnce((_job, signal) => {
        sending.resolve(signal);
        return new Promise(() => undefined);
      });
      const result = queue.submit(command('timed-out'));
      const signal = await sending.promise;
      await vi.advanceTimersByTimeAsync(8_000);
      expect(signal.aborted).toBe(true);
      expect(await result).toEqual({ kind: 'queued' });
      expect(await store.list(owner)).toMatchObject([{ key: 'timed-out', state: 'pending' }]);
    } finally {
      vi.useRealTimers();
    }
  });

  it('falls back to one online attempt when a writable queue is unavailable but its backlog is empty', async () => {
    const { queue, store, send, verify, setOnline } = setup();
    vi.spyOn(store, 'put').mockRejectedValue(new QueueStorageError('Database disabled'));
    expect(await queue.submit(command('fallback'))).toMatchObject({ kind: 'sent' });
    expect(queue.getSnapshot().mode).toBe('storage-unavailable');
    expect(send.mock.calls[0][0]).toMatchObject({ owner, key: 'fallback' });
    expect(verify).toHaveBeenCalledTimes(1);

    setOnline(false);
    await expect(queue.submit(command('unsaved'))).rejects.toThrow('could not save');
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('cannot overtake unknown earlier writes when the storage cannot be read', async () => {
    const { queue, store, send } = setup();
    vi.spyOn(store, 'put').mockRejectedValue(new QueueStorageError('Database disabled'));
    vi.spyOn(store, 'list').mockRejectedValue(new QueueStorageError('Database disabled'));
    await expect(queue.submit(command('new-write'))).rejects.toThrow('could not save');
    expect(send).not.toHaveBeenCalled();
  });

  it('does not send through a known backlog when an enqueue fails', async () => {
    const { queue, store, send, setOnline } = setup();
    setOnline(false);
    expect(await queue.submit(command('saved'))).toEqual({ kind: 'queued' });
    vi.spyOn(store, 'put').mockRejectedValueOnce(new QueueStorageError('Quota exceeded'));
    setOnline(true);
    await expect(queue.submit(command('bypass'))).rejects.toThrow('Earlier writes are still queued');
    expect(send).not.toHaveBeenCalled();
  });

  it('rejects a key collision without attempting a storage fallback', async () => {
    const { queue, send, setOnline } = setup();
    setOnline(false);
    await queue.submit(command('reused'));
    setOnline(true);
    await expect(queue.submit({ ...command('reused'), body: { goodQty: 7 } })).rejects.toThrow(
      QueueInputError,
    );
    expect(send).not.toHaveBeenCalled();
  });
});
