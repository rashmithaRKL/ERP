import { QueueStorageError } from './store';
import type { QueueInput, QueueJob, QueueOwner, QueueStore } from './store';

export type QueueMode = 'ready' | 'syncing' | 'offline' | 'sign-in' | 'blocked' | 'storage-unavailable';
export type QueueSnapshot = { mode: QueueMode; entries: readonly QueueJob[] };
export type QueueSubmission = { path: string; body: unknown; label: string; key?: string };
export type QueueSubmitResult = { kind: 'sent'; value: unknown } | { kind: 'queued' };

type ReplayDependencies = {
  store: QueueStore;
  isQueueablePath(path: string): boolean;
  verifyQueueSession(owner: QueueOwner, signal: AbortSignal): Promise<void>;
  sendQueuedWrite(job: QueueJob, signal: AbortSignal): Promise<unknown>;
  isOnline(): boolean;
  now(): number;
  makeKey(): string;
};

type ReplayEvents = {
  onChanged?(): void;
  onDelivered?(job: QueueJob): void | Promise<void>;
};
type ReplaySession = ReplayEvents & { controller: AbortController };
type Failure = 'conflict' | 'permission' | 'validation' | 'rejected' | 'unsupported';
type Attempt =
  | { kind: 'sent'; value: unknown }
  | { kind: 'blocked'; failure: Failure }
  | { kind: 'offline' | 'sign-in' | 'interrupted' };

const REQUEST_TIMEOUT_MS = 8_000;
const LEASE_MS = 30_000;
const RECHECK_MS = 10_000;
const SUBMIT_WAIT_MS = 9_000;
const QUEUED = { kind: 'queued' } as const;
const NOT_SAVED = 'This browser could not save the write. Reconnect and try again.';

function authRequired(error: unknown) {
  const issue = error as { kind?: string; status?: number } | null;
  return issue?.kind === 'sign-in' || issue?.status === 401;
}

function sendFailure(error: unknown): Attempt {
  if (authRequired(error)) return { kind: 'sign-in' };
  const { status } = (error as { status?: number } | null) ?? {};
  if (!status || status < 400 || status >= 500 || status === 408 || status === 425 || status === 429)
    return { kind: 'offline' };
  if (status === 409) return { kind: 'blocked', failure: 'conflict' };
  if (status === 403) return { kind: 'blocked', failure: 'permission' };
  if (status === 400 || status === 422) return { kind: 'blocked', failure: 'validation' };
  return { kind: 'blocked', failure: 'rejected' };
}

/** One owner per engine. The database lease coordinates engines running in different tabs. */
export class OfflineQueueEngine {
  private session?: ReplaySession;
  private entries: readonly QueueJob[] = [];
  private snapshot: QueueSnapshot;
  private listeners = new Set<() => void>();
  private work: Promise<unknown> = Promise.resolve();
  private background?: { session: ReplaySession; task: Promise<void> };
  private waiting?: 'offline' | 'sign-in';
  private retryAt = 0;
  private working = false;
  private storageIssue?: 'read' | 'write';
  private submissions = new Map<string, Set<(value: QueueSubmitResult) => void>>();
  private fallbackWrites = new Map<
    string,
    { input: QueueInput; session: ReplaySession; task: Promise<QueueSubmitResult> }
  >();

  constructor(
    private readonly owner: QueueOwner,
    private readonly deps: ReplayDependencies,
  ) {
    this.snapshot = { mode: deps.isOnline() ? 'ready' : 'offline', entries: this.entries };
  }

  start(events: ReplayEvents = {}) {
    this.stop();
    this.session = { ...events, controller: new AbortController() };
    this.waiting = undefined;
    this.retryAt = 0;
    this.publish();
  }

  stop = () => {
    const session = this.session;
    if (!session) return;
    this.session = undefined;
    session.controller.abort();
    this.publish();
  };

  getSnapshot = () => this.snapshot;

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  sync = (wake = false): Promise<void> => {
    const session = this.session;
    if (!session) return Promise.resolve();
    if (wake) this.retryAt = 0;
    this.publish();
    if (this.background?.session === session) return this.background.task;
    const task = this.inOrder(() => this.drain(session));
    this.background = { session, task };
    const clear = () => {
      if (this.background?.task === task) this.background = undefined;
    };
    void task.then(clear, clear);
    return task;
  };

  submit = async ({ path, body, label, key }: QueueSubmission): Promise<QueueSubmitResult> => {
    const session = this.requireSession();
    if (!this.deps.isQueueablePath(path)) throw new Error('This write is unavailable for offline saving.');
    const json = JSON.stringify(body);
    if (json === undefined) throw new Error('This write could not be prepared.');
    const input = {
      owner: this.owner,
      key: key ?? this.deps.makeKey(),
      path,
      body: json,
      label,
      createdAt: this.deps.now(),
    };

    let received: (value: QueueSubmitResult) => void = () => undefined;
    const confirmation = new Promise<QueueSubmitResult>((resolve) => {
      received = resolve;
    });
    const observers = this.submissions.get(input.key) ?? new Set();
    observers.add(received);
    this.submissions.set(input.key, observers);
    let timer: ReturnType<typeof setTimeout> | undefined;

    try {
      try {
        await this.deps.store.put(input);
      } catch (error) {
        if (!(error instanceof QueueStorageError)) throw error;
        this.writeFailed(session);
        return await this.fallback(input, session);
      }
      if (!this.isCurrent(session)) return QUEUED;
      this.storageIssue = undefined;
      session.onChanged?.();
      const scan = this.inOrder(() => this.drain(session, input.key));
      const queued = new Promise<QueueSubmitResult>((resolve) => {
        timer = setTimeout(() => resolve(QUEUED), SUBMIT_WAIT_MS);
      });
      return await Promise.race([confirmation, scan.then(() => QUEUED), queued]);
    } finally {
      clearTimeout(timer);
      observers.delete(received);
      if (!observers.size) this.submissions.delete(input.key);
    }
  };

  retry = async (id: number) => {
    const session = this.requireSession();
    try {
      if (!(await this.deps.store.retry(this.owner, id)))
        throw new Error('This write is no longer waiting for review.');
    } catch (error) {
      if (!(error instanceof QueueStorageError)) throw error;
      this.writeFailed(session);
      throw new Error('This browser could not update the saved write.');
    }
    if (!this.isCurrent(session)) return;
    this.storageIssue = undefined;
    session.onChanged?.();
    await this.refresh(session);
    void this.sync(true);
  };

  discard = async (id: number) => {
    const session = this.requireSession();
    try {
      if (!(await this.deps.store.discard(this.owner, id, this.deps.now())))
        throw new Error('This write is already syncing or has left the queue.');
    } catch (error) {
      if (!(error instanceof QueueStorageError)) throw error;
      this.writeFailed(session);
      throw new Error('This browser could not discard the saved write.');
    }
    if (!this.isCurrent(session)) return;
    this.storageIssue = undefined;
    session.onChanged?.();
    await this.refresh(session);
    void this.sync();
  };

  private requireSession() {
    if (!this.session) throw new Error('Sign in to resume saved writes.');
    return this.session;
  }

  private isCurrent(session: ReplaySession) {
    return this.session === session;
  }

  private inOrder<T>(operation: () => Promise<T>) {
    const task = this.work.then(operation);
    this.work = task.catch(() => undefined);
    return task;
  }

  private publish() {
    const mode = this.mode();
    if (mode === this.snapshot.mode && this.entries === this.snapshot.entries) return;
    this.snapshot = { mode, entries: this.entries };
    this.listeners.forEach((listener) => listener());
  }

  private mode(): QueueMode {
    const head = this.entries[0];
    if (!this.session) return 'sign-in';
    if (this.storageIssue) return 'storage-unavailable';
    if (this.waiting === 'sign-in') return 'sign-in';
    if (head?.state === 'blocked') return 'blocked';
    if (!this.deps.isOnline() || this.waiting === 'offline') return 'offline';
    if (this.working || (head?.lease && head.lease.until > this.deps.now())) return 'syncing';
    return 'ready';
  }

  private async refresh(session: ReplaySession) {
    if (!this.isCurrent(session)) return false;
    try {
      const entries = await this.deps.store.list(this.owner);
      if (!this.isCurrent(session)) return false;
      this.entries = entries;
      if (this.storageIssue === 'read') this.storageIssue = undefined;
      this.publish();
      return true;
    } catch (error) {
      if (!(error instanceof QueueStorageError)) throw error;
      if (this.isCurrent(session)) {
        this.storageIssue ??= 'read';
        this.publish();
      }
      return false;
    }
  }

  private writeFailed(session: ReplaySession) {
    if (!this.isCurrent(session)) return;
    this.storageIssue = 'write';
    this.publish();
  }

  private async drain(session: ReplaySession, untilKey?: string) {
    while (await this.refresh(session)) {
      const head = this.entries[0];
      const now = this.deps.now();
      if (!head && this.waiting === 'offline') {
        this.waiting = undefined;
        this.retryAt = 0;
        this.publish();
      }
      if (!head || head.state === 'blocked' || !this.deps.isOnline() || now < this.retryAt) return;

      const token = this.deps.makeKey();
      try {
        const job = await this.deps.store.claimNext(this.owner, { token, until: now + LEASE_MS }, now);
        if (!job) {
          await this.refresh(session);
          return;
        }
        const attempt = await this.replay(job, session);
        const settled = await this.deps.store.settle(
          this.owner,
          job.id,
          token,
          attempt.kind === 'blocked'
            ? { state: 'blocked', failure: attempt.failure }
            : { state: attempt.kind === 'sent' ? 'done' : 'pending' },
        );
        if (!this.isCurrent(session)) return;
        this.storageIssue = undefined;
        if (settled && (attempt.kind === 'sent' || attempt.kind === 'blocked')) session.onChanged?.();
        if (attempt.kind === 'sent' && job.key !== untilKey && settled) continue;
        await this.refresh(session);
        return;
      } catch (error) {
        if (!(error instanceof QueueStorageError)) throw error;
        this.writeFailed(session);
        return;
      }
    }
  }

  private async replay(job: QueueJob, session: ReplaySession): Promise<Attempt> {
    if (!this.isCurrent(session)) return { kind: 'interrupted' };
    this.working = true;
    this.publish();
    try {
      const attempt = await this.attempt(job, session);
      if (attempt.kind === 'sent') {
        const confirmed: QueueSubmitResult = { kind: 'sent', value: attempt.value };
        this.submissions.get(job.key)?.forEach((observer) => observer(confirmed));
        this.delivered(session, job);
      }
      if (this.isCurrent(session)) {
        this.waiting = attempt.kind === 'offline' || attempt.kind === 'sign-in' ? attempt.kind : undefined;
        this.retryAt = this.waiting ? this.deps.now() + RECHECK_MS : 0;
      }
      return attempt;
    } finally {
      this.working = false;
      this.publish();
    }
  }

  private async attempt(job: QueueJob, session: ReplaySession): Promise<Attempt> {
    if (!this.deps.isQueueablePath(job.path)) return { kind: 'blocked', failure: 'unsupported' };
    const signal = session.controller.signal;
    if (signal.aborted) return { kind: 'interrupted' };
    const request = new AbortController();
    const expires = Math.min(this.deps.now() + REQUEST_TIMEOUT_MS, job.lease?.until ?? Infinity);
    const interrupted = (): Attempt => ({ kind: signal.aborted ? 'interrupted' : 'offline' });
    const abort = () => request.abort();
    const cancellation = new Promise<Attempt>((resolve) => {
      request.signal.addEventListener('abort', () => resolve(interrupted()), { once: true });
    });
    signal.addEventListener('abort', abort, { once: true });
    const timer = setTimeout(abort, Math.max(0, expires - this.deps.now()));
    const exchange = async (): Promise<Attempt> => {
      try {
        await this.deps.verifyQueueSession(this.owner, request.signal);
      } catch (error) {
        if (request.signal.aborted) return interrupted();
        return { kind: authRequired(error) ? 'sign-in' : 'offline' };
      }
      if (request.signal.aborted || this.deps.now() >= expires) return interrupted();
      try {
        return { kind: 'sent', value: await this.deps.sendQueuedWrite(job, request.signal) };
      } catch (error) {
        return request.signal.aborted ? interrupted() : sendFailure(error);
      }
    };
    try {
      return await Promise.race([cancellation, exchange()]);
    } finally {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
    }
  }

  private delivered(session: ReplaySession, job: QueueJob) {
    void Promise.resolve()
      .then(() => this.isCurrent(session) && session.onDelivered?.(job))
      .catch(() => undefined);
  }

  private fallback(input: QueueInput, session: ReplaySession) {
    const existing = this.fallbackWrites.get(input.key);
    if (existing?.session === session) {
      if (existing.input.path !== input.path || existing.input.body !== input.body)
        return Promise.reject(new Error('This write key is already in use.'));
      return existing.task;
    }
    const task = this.inOrder(async (): Promise<QueueSubmitResult> => {
      if (!(await this.refresh(session))) throw new Error(NOT_SAVED);
      if (!this.isCurrent(session)) throw new Error('Sign in to resume saved writes.');
      if (this.entries.length)
        throw new Error('This browser could not save the write. Earlier writes are still queued.');
      if (!this.deps.isOnline()) throw new Error(NOT_SAVED);

      const job: QueueJob = { ...input, id: 0, state: 'pending' };
      const attempt = await this.attempt(job, session);
      if (attempt.kind === 'sent') {
        this.delivered(session, job);
        return attempt;
      }
      if (attempt.kind === 'sign-in' || attempt.kind === 'interrupted')
        throw new Error('This write could not be saved. Sign in and try again.');
      if (attempt.kind === 'blocked')
        throw new Error('The server rejected this write and the browser could not save it.');
      throw new Error(
        'This browser could not save the write or confirm delivery. Reconnect and retry the same write.',
      );
    });
    this.fallbackWrites.set(input.key, { input, session, task });
    const clear = () => {
      if (this.fallbackWrites.get(input.key)?.task === task) this.fallbackWrites.delete(input.key);
    };
    void task.then(clear, clear);
    return task;
  }
}
