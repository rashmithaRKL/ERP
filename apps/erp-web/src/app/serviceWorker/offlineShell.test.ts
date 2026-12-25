import { describe, expect, it, vi } from 'vitest';
import { pendingUpdate, subscribeUpdate, watchUpdates } from './register';
import type { ShellContainer, ShellRegistration } from './register';
import { buildIdOf, serviceWorkerSource, shellFiles, SHELL_CACHE_PREFIX } from './shell';

const built = [
  'index.html',
  'sw.js',
  'favicon.svg',
  'manifest.webmanifest',
  'icons',
  'icons\\icon-192.png',
  'assets',
  'assets/index-aBcD_123.js',
  'assets/index-aBcD_123.js.map',
  'assets/index-aBcD_123.css',
  'assets/dm-sans-latin-wght-normal-Xy12_ab3.woff2',
  'packaged-web/../application.yml',
];

describe('the shell file list', () => {
  it('keeps the index page, hashed assets, fonts, manifest and icons, and nothing else', () => {
    expect(shellFiles(built)).toEqual([
      '/assets/dm-sans-latin-wght-normal-Xy12_ab3.woff2',
      '/assets/index-aBcD_123.css',
      '/assets/index-aBcD_123.js',
      '/favicon.svg',
      '/icons/icon-192.png',
      '/index.html',
      '/manifest.webmanifest',
    ]);
  });

  it('gives each build its own id', async () => {
    const one = [{ name: '/index.html', bytes: new TextEncoder().encode('a') }];
    const two = [{ name: '/index.html', bytes: new TextEncoder().encode('b') }];
    expect(await buildIdOf(one)).toMatch(/^[0-9a-f]{16}$/);
    expect(await buildIdOf(one)).toBe(await buildIdOf([...one]));
    expect(await buildIdOf(one)).not.toBe(await buildIdOf(two));
    expect(() => serviceWorkerSource('../x', [])).toThrow(/Invalid build id/);
  });
});

// ------------------------------------------------------------------ the generated worker, run against a fake scope

type Handler = (event: Record<string, unknown>) => void;

function fakeScope(network: (url: string) => Promise<Response>) {
  const stores = new Map<string, Map<string, Response>>();
  const handlers = new Map<string, Handler>();
  const fetched: string[] = [];
  const scope = {
    location: { origin: 'https://till.example' },
    clients: { claim: vi.fn(async () => undefined) },
    skipWaiting: vi.fn(async () => undefined),
    addEventListener: (type: string, handler: Handler) => void handlers.set(type, handler),
    fetch: (request: Request | string) => {
      const url = typeof request === 'string' ? request : request.url;
      fetched.push(url);
      return network(url);
    },
    caches: {
      open: async (name: string) => {
        const store = stores.get(name) ?? new Map<string, Response>();
        stores.set(name, store);
        return {
          addAll: async (paths: string[]) => {
            for (const path of paths) store.set(path, await network(scope.location.origin + path));
          },
          match: async (path: string) => store.get(path)?.clone(),
        };
      },
      keys: async () => [...stores.keys()],
      delete: async (name: string) => stores.delete(name),
    },
  };
  return { scope, stores, handlers, fetched };
}

function run(source: string, scope: unknown) {
  new Function('self', source)(scope);
}

async function dispatch(handlers: Map<string, Handler>, type: string, extra: Record<string, unknown> = {}) {
  let waited: Promise<unknown> = Promise.resolve();
  let response: Promise<Response> | undefined;
  handlers.get(type)?.({
    ...extra,
    waitUntil: (promise: Promise<unknown>) => void (waited = promise),
    respondWith: (promise: Promise<Response>) => void (response = promise),
  });
  await waited;
  return response;
}

const files = ['/assets/index-aBcD_123.js', '/index.html'];
const ok = (body: string) => Promise.resolve(new Response(body, { status: 200 }));

describe('the app-shell worker', () => {
  it('keeps the shell at install, opens the saved page offline and never answers API requests', async () => {
    const online = { up: true };
    const { scope, stores, handlers, fetched } = fakeScope((url) =>
      online.up ? ok('from network ' + url) : Promise.reject(new TypeError('Failed to fetch')),
    );
    run(serviceWorkerSource('0123456789abcdef', files), scope);
    await dispatch(handlers, 'install');
    expect([...stores.get(SHELL_CACHE_PREFIX + '0123456789abcdef')!.keys()]).toEqual(files);

    online.up = false;
    const navigate = { method: 'GET', mode: 'navigate', url: 'https://till.example/pos?panel=pay' };
    const shell = await dispatch(handlers, 'fetch', { request: navigate });
    expect(await shell!.text()).toBe('from network https://till.example/index.html');

    const asset = { method: 'GET', mode: 'no-cors', url: 'https://till.example/assets/index-aBcD_123.js' };
    expect(await (await dispatch(handlers, 'fetch', { request: asset }))!.text()).toContain(
      'index-aBcD_123.js',
    );

    fetched.length = 0;
    for (const url of [
      'https://till.example/api/pos/till',
      'https://till.example/api',
      'https://cdn.example/x.js',
    ]) {
      expect(
        await dispatch(handlers, 'fetch', { request: { method: 'GET', mode: 'cors', url } }),
      ).toBeUndefined();
    }
    const post = { method: 'POST', mode: 'cors', url: 'https://till.example/index.html' };
    expect(await dispatch(handlers, 'fetch', { request: post })).toBeUndefined();
    const other = { method: 'GET', mode: 'cors', url: 'https://till.example/assets/unknown-aBcD_123.js' };
    expect(await dispatch(handlers, 'fetch', { request: other })).toBeUndefined();
    expect(fetched).toEqual([]);
  });

  it('serves the server page while it answers, and the saved page when it fails', async () => {
    const status = { code: 200 };
    const { scope, handlers } = fakeScope(
      async (url) => new Response('network ' + url, { status: status.code }),
    );
    run(serviceWorkerSource('0123456789abcdef', files), scope);
    await dispatch(handlers, 'install');
    const navigate = { method: 'GET', mode: 'navigate', url: 'https://till.example/pos' };
    expect(await (await dispatch(handlers, 'fetch', { request: navigate }))!.text()).toBe(
      'network https://till.example/pos',
    );
    status.code = 503;
    expect(await (await dispatch(handlers, 'fetch', { request: navigate }))!.text()).toBe(
      'network https://till.example/index.html',
    );
  });

  it('deletes older shells on activate and takes over only when the page asks', async () => {
    const { scope, stores, handlers } = fakeScope(() => ok('x'));
    await scope.caches.open(SHELL_CACHE_PREFIX + 'old0old0old0old0');
    await scope.caches.open('someone-else');
    run(serviceWorkerSource('0123456789abcdef', files), scope);
    await dispatch(handlers, 'install');
    expect(scope.skipWaiting).not.toHaveBeenCalled();
    await dispatch(handlers, 'activate');
    expect([...stores.keys()].sort()).toEqual([SHELL_CACHE_PREFIX + '0123456789abcdef', 'someone-else']);
    expect(scope.clients.claim).toHaveBeenCalled();
    handlers.get('message')!({ data: 'something' });
    expect(scope.skipWaiting).not.toHaveBeenCalled();
    handlers.get('message')!({ data: 'skip-waiting' });
    expect(scope.skipWaiting).toHaveBeenCalledOnce();
  });
});

describe('the update prompt', () => {
  function fakes(controller: unknown) {
    const listeners: Record<string, () => void> = {};
    const worker = {
      state: 'installing',
      postMessage: vi.fn(),
      addEventListener: (_: string, l: () => void) => void (listeners.state = l),
    };
    const registration: ShellRegistration = {
      waiting: null,
      installing: worker,
      addEventListener: (_, l) => void (listeners.updatefound = l),
      update: async () => undefined,
    };
    const container: ShellContainer = {
      controller,
      addEventListener: (_, l) => void (listeners.controllerchange = l),
    };
    return { listeners, worker, registration, container };
  }

  it('offers a new build, swaps only after Reload, and reloads once it controls the page', () => {
    const reload = vi.fn();
    const seen = vi.fn();
    const stop = subscribeUpdate(seen);
    const { listeners, worker, registration, container } = fakes({});
    watchUpdates(registration, container, reload);
    listeners.updatefound();
    expect(pendingUpdate()).toBeNull();
    worker.state = 'installed';
    listeners.state();
    expect(seen).toHaveBeenCalled();
    // A controller change the user did not ask for (another tab) does not reload this one.
    listeners.controllerchange();
    expect(reload).not.toHaveBeenCalled();
    expect(worker.postMessage).not.toHaveBeenCalled();
    pendingUpdate()!();
    expect(worker.postMessage).toHaveBeenCalledWith('skip-waiting');
    listeners.controllerchange();
    expect(reload).toHaveBeenCalledOnce();
    expect(pendingUpdate()).toBeNull();
    stop();
  });

  it('does not offer the first install as an update', () => {
    const { listeners, worker, registration, container } = fakes(null);
    watchUpdates(registration, container, vi.fn());
    listeners.updatefound();
    worker.state = 'installed';
    listeners.state();
    expect(pendingUpdate()).toBeNull();
  });
});
