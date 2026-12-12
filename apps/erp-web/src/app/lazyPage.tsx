import { use } from 'react';
import type { ComponentType } from 'react';

type PageModule = { default: ComponentType };

/** A route page in its own chunk. Render it like a component; `preload()` starts (or reuses) the download. */
export type LazyPage = ComponentType & { preload: () => Promise<PageModule> };

/** A page download that remembers its result where React's `use()` reads it: a settled promise React has not seen. */
type PageDownload = Promise<PageModule> & { status?: 'fulfilled'; value?: PageModule };

/**
 * Code-split route page for the registry in `routes.tsx`: `lazyPage(() => import('../pages/MyPage'))`.
 *
 * Until its chunk has loaded the page suspends to the shell's `<Suspense>` skeleton. Once loaded it renders
 * synchronously, so a page preloaded on hover, focus or idle never flashes the skeleton. A failed download is not
 * remembered: the next `preload()` or render tries again.
 *
 * The route calls `use()` on every render. Skipping it once the chunk had loaded (`loaded ?? use(...)`) made React warn
 * "called use() to suspend in a previous render but did not call use() when it finished" whenever a page suspended on
 * mount, e.g. a cashier redirected to /pos before its chunk arrived. The download is marked fulfilled instead, so
 * `use()` returns the module without suspending.
 */
export function lazyPage(load: () => Promise<PageModule>): LazyPage {
  let pending: PageDownload | undefined;
  const preload = (): Promise<PageModule> => {
    if (pending) return pending;
    const download: PageDownload = load().then(
      (module) => {
        download.status = 'fulfilled';
        download.value = module;
        return module;
      },
      (error: unknown) => {
        pending = undefined;
        throw error;
      },
    );
    return (pending = download);
  };
  function LazyRoute() {
    const Page = use(preload()).default;
    return <Page />;
  }
  return Object.assign(LazyRoute, { preload });
}

const whenIdle = (callback: () => void) => {
  if (typeof window.requestIdleCallback === 'function')
    window.requestIdleCallback(callback, { timeout: 4000 });
  else setTimeout(callback, 250);
};

/**
 * Downloads page chunks one at a time while the browser is idle, so later navigation does not wait for the network.
 * Skipped when the browser asks to save data. Returns a function that stops the remaining downloads.
 */
export function preloadWhenIdle(pages: LazyPage[]): () => void {
  const connection = (navigator as Navigator & { connection?: { saveData?: boolean } }).connection;
  if (connection?.saveData) return () => undefined;
  let stopped = false;
  const queue = [...pages];
  const next = () => {
    const page = queue.shift();
    if (stopped || !page) return;
    whenIdle(() => {
      if (!stopped) page.preload().then(next, next);
    });
  };
  next();
  return () => {
    stopped = true;
  };
}
