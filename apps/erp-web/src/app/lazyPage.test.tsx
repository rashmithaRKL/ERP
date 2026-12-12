import { Suspense } from 'react';
import type { ReactNode } from 'react';
import { renderToReadableStream, renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { lazyPage } from './lazyPage';

const Page = () => <h1>Point of sale</h1>;

async function html(element: ReactNode) {
  const stream = await renderToReadableStream(element);
  await stream.allReady;
  return new Response(stream).text();
}

describe('lazyPage', () => {
  it('downloads the chunk once and marks the download fulfilled for use()', async () => {
    const load = vi.fn(async () => ({ default: Page }));
    const page = lazyPage(load);
    const first = page.preload();
    expect(page.preload()).toBe(first);
    const module = await first;
    expect(load).toHaveBeenCalledTimes(1);
    // React's use() reads a fulfilled status synchronously, so the route keeps calling use() on every render
    // instead of skipping it once loaded (the cashier's "did not call use() when it finished" warning).
    expect(first).toMatchObject({ status: 'fulfilled', value: module });
  });

  it('renders a loaded page without suspending', async () => {
    const page = lazyPage(async () => ({ default: Page }));
    await page.preload();
    const Route = page;
    // renderToStaticMarkup cannot wait: a suspending use() would leave only the fallback.
    expect(
      renderToStaticMarkup(
        <Suspense fallback={<p>Loading</p>}>
          <Route />
        </Suspense>,
      ),
    ).toBe('<h1>Point of sale</h1>');
  });

  it('suspends to the fallback until a page that was not preloaded arrives', async () => {
    const Route = lazyPage(async () => ({ default: Page }));
    expect(
      await html(
        <Suspense fallback={<p>Loading</p>}>
          <Route />
        </Suspense>,
      ),
    ).toContain('<h1>Point of sale</h1>');
  });

  it('retries a failed download on the next preload', async () => {
    const load = vi
      .fn<() => Promise<{ default: typeof Page }>>()
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce({ default: Page });
    const page = lazyPage(load);
    await expect(page.preload()).rejects.toThrow('offline');
    await expect(page.preload()).resolves.toEqual({ default: Page });
    expect(load).toHaveBeenCalledTimes(2);
  });
});
