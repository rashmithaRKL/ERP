export type QueueOwner = { tenantId: string; userId: string };

export type QueueInput = {
  owner: QueueOwner;
  key: string;
  path: string;
  body: string;
  label: string;
  createdAt: number;
};

type QueueLease = { token: string; until: number };
type QueueOutcome = { state: 'done' | 'pending' | 'blocked'; failure?: string };

export type QueueJob = QueueInput & {
  id: number;
  state: 'pending' | 'blocked';
  failure?: string;
  lease?: QueueLease;
};

export interface QueueStore {
  put(input: QueueInput): Promise<QueueJob>;
  list(owner: QueueOwner): Promise<QueueJob[]>;
  claimNext(owner: QueueOwner, lease: QueueLease, now: number): Promise<QueueJob | null>;
  settle(owner: QueueOwner, id: number, token: string, outcome: QueueOutcome): Promise<boolean>;
  retry(owner: QueueOwner, id: number): Promise<boolean>;
  discard(owner: QueueOwner, id: number, now: number): Promise<boolean>;
}

export class QueueStorageError extends Error {
  constructor(message: string, cause?: unknown) {
    super(message, { cause });
    this.name = 'QueueStorageError';
  }
}

export class QueueInputError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'QueueInputError';
  }
}

const DATABASE = 'dexlanka-offline-queue';
const JOBS = 'jobs';
const OWNER_ID = 'ownerAndId';
const OWNER_KEY = 'ownerAndKey';
const OWNER_FIELDS = ['owner.tenantId', 'owner.userId'];

function openQueue(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const unavailable = (cause: unknown) =>
      new QueueStorageError('The browser could not open offline queue storage.', cause);
    let request: IDBOpenDBRequest;
    try {
      request = globalThis.indexedDB.open(DATABASE, 1);
    } catch (cause) {
      reject(unavailable(cause));
      return;
    }

    let blocked = false;
    request.onblocked = () => {
      blocked = true;
      reject(new QueueStorageError('Another tab is blocking access to offline queue storage.'));
    };
    request.onupgradeneeded = () => {
      try {
        const jobs = request.result.createObjectStore(JOBS, { keyPath: 'id', autoIncrement: true });
        jobs.createIndex(OWNER_ID, [...OWNER_FIELDS, 'id'], { unique: true });
        jobs.createIndex(OWNER_KEY, [...OWNER_FIELDS, 'key'], { unique: true });
      } catch (cause) {
        request.transaction?.abort();
        reject(unavailable(cause));
      }
    };
    request.onerror = () => reject(unavailable(request.error));
    request.onsuccess = () => {
      const database = request.result;
      if (blocked) {
        database.close();
        return;
      }
      database.onversionchange = () => database.close();
      resolve(database);
    };
  });
}

type ReadRequest = <T>(request: IDBRequest<T>, receive: (value: T) => void) => void;

async function transact<T>(
  mode: 'readonly' | 'readwrite',
  operation: (jobs: IDBObjectStore, read: ReadRequest, complete: (value: T) => void) => void,
): Promise<T> {
  const database = await openQueue();
  try {
    const transaction = database.transaction(JOBS, mode, {
      durability: mode === 'readwrite' ? 'strict' : 'default',
    });
    return await new Promise<T>((resolve, reject) => {
      let result: T;
      let abortCause: unknown;
      transaction.oncomplete = () => resolve(result);
      transaction.onabort = () => reject(abortCause ?? transaction.error);

      const run = (action: () => void) => {
        try {
          action();
        } catch (cause) {
          abortCause = cause;
          transaction.abort();
        }
      };
      // Enqueue follow-up requests inside the active transaction's success callback.
      const read: ReadRequest = (request, receive) => {
        request.onsuccess = () => run(() => receive(request.result));
      };
      run(() =>
        operation(transaction.objectStore(JOBS), read, (value) => {
          result = value;
        }),
      );
    });
  } catch (cause) {
    if (cause instanceof QueueInputError) throw cause;
    throw new QueueStorageError('The browser could not complete the offline queue operation.', cause);
  } finally {
    database.close();
  }
}

type OwnerKey = [tenantId: string, userId: string];

function ownerKey(owner: QueueOwner | undefined): OwnerKey {
  const { tenantId, userId } = owner ?? {};
  if (typeof tenantId !== 'string' || !tenantId || typeof userId !== 'string' || !userId) {
    throw new QueueInputError('Offline queue operations require a tenant and user.');
  }
  return [tenantId, userId];
}

function ownerRange(owner: OwnerKey): IDBKeyRange {
  return IDBKeyRange.bound(owner, [...owner, Infinity]);
}

type JobChange = QueueJob | 'delete' | undefined;

async function changeJob(
  owner: QueueOwner,
  id: number,
  change: (job: QueueJob) => JobChange,
): Promise<boolean> {
  const scopedId = [...ownerKey(owner), id];
  return transact('readwrite', (jobs, read, complete) => {
    read(jobs.index(OWNER_ID).get(scopedId), (job: QueueJob | undefined) => {
      const next = job && change(job);
      if (next === 'delete') jobs.delete(id);
      else if (next) jobs.put(next);
      complete(next !== undefined);
    });
  });
}

function withState(job: QueueJob, state: QueueJob['state'], failure?: string): QueueJob {
  const next = { ...job, state };
  delete next.lease;
  if (failure === undefined) delete next.failure;
  else next.failure = failure;
  return next;
}

export const queueStore: QueueStore = {
  async put(input) {
    const [tenantId, userId] = ownerKey(input?.owner);
    const { key, path, body, label, createdAt } = input;
    if (
      typeof key !== 'string' ||
      typeof path !== 'string' ||
      typeof body !== 'string' ||
      typeof label !== 'string' ||
      !Number.isFinite(createdAt)
    ) {
      throw new QueueInputError('The offline queue entry is invalid.');
    }
    const job = { owner: { tenantId, userId }, key, path, body, label, createdAt, state: 'pending' as const };
    return transact('readwrite', (jobs, read, complete) => {
      read(jobs.index(OWNER_KEY).get([tenantId, userId, key]), (existing: QueueJob | undefined) => {
        if (existing) {
          if (existing.path !== path || existing.body !== body) {
            throw new QueueInputError('This offline queue key already belongs to another request.');
          }
          complete(existing);
          return;
        }
        read(jobs.add(job), (id) => complete({ ...job, id: id as number }));
      });
    });
  },

  async list(owner) {
    const scope = ownerKey(owner);
    return transact<QueueJob[]>('readonly', (jobs, read, complete) => {
      read(jobs.index(OWNER_ID).getAll(ownerRange(scope)), complete);
    });
  },

  async claimNext(owner, lease, now) {
    const scope = ownerKey(owner);
    const { token, until } = lease;
    if (typeof token !== 'string' || !token || !Number.isFinite(until) || !Number.isFinite(now)) {
      throw new QueueInputError('The offline queue lease is invalid.');
    }
    return transact<QueueJob | null>('readwrite', (jobs, read, complete) => {
      read(jobs.index(OWNER_ID).get(ownerRange(scope)), (job: QueueJob | undefined) => {
        if (!job || job.state === 'blocked' || (job.lease && job.lease.until > now)) {
          complete(null);
          return;
        }
        const claimed = { ...job, lease: { token, until } };
        jobs.put(claimed);
        complete(claimed);
      });
    });
  },

  settle(owner, id, token, { state, failure }) {
    return changeJob(owner, id, (job) => {
      if (!job.lease || job.lease.token !== token) return undefined;
      return state === 'done' ? 'delete' : withState(job, state, failure);
    });
  },

  retry(owner, id) {
    return changeJob(owner, id, (job) => (job.state === 'blocked' ? withState(job, 'pending') : undefined));
  },

  discard(owner, id, now) {
    return changeJob(owner, id, (job) => (!job.lease || job.lease.until <= now ? 'delete' : undefined));
  },
};
