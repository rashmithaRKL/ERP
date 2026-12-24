import { describe, expect, it } from 'vitest';

async function stylesheet(name: string) {
  // The stylesheet as written (Vitest turns CSS imports into empty modules); node:fs without @types/node.
  const fs = (await import(/* @vite-ignore */ 'node:' + 'fs')) as {
    readFileSync: (path: URL, encoding: 'utf8') => string;
  };
  return fs.readFileSync(new URL(name, import.meta.url), 'utf8').replaceAll(/\/\*[\s\S]*?\*\//g, '');
}

/** The body of the first `@media` block whose condition is exactly `query` (balanced braces). */
function mediaBlock(css: string, query: string) {
  const start = css.indexOf(`@media ${query} {`);
  if (start < 0) return '';
  let depth = 0;
  for (let i = css.indexOf('{', start); i < css.length; i++) {
    if (css[i] === '{') depth++;
    else if (css[i] === '}' && --depth === 0) return css.slice(start, i + 1);
  }
  return '';
}

function rule(block: string, selector: string) {
  const at = block.indexOf(`${selector} {`);
  return at < 0 ? '' : block.slice(at, block.indexOf('}', at) + 1);
}

/**
 * The till is a fixed POS panel (layout itself is checked in a browser at 1366x768 to 820x1180; jsdom has no layout):
 * these rules are what keeps the page from scrolling and the pay controls in view, so a later edit cannot drop them.
 */
describe('fixed till panel stylesheet', () => {
  it('fills the viewport under the header from 600 x 600 up, and only while a sale is on screen', async () => {
    const fit = mediaBlock(await stylesheet('./pos-sale.css'), '(min-width: 600px) and (min-height: 600px)');
    expect(fit).not.toBe('');
    const shell = rule(fit, '.app-shell > .main-shell:has(> main .pos-sale)');
    expect(shell).toMatch(/flex-direction: column/);
    expect(shell).toMatch(/height: 100dvh/);
    expect(rule(fit, '.app-shell > .main-shell > main:has(.pos-sale)')).toMatch(
      /min-height: 0;.*overflow: hidden/s,
    );
    expect(rule(fit, '.app-shell > .main-shell > main:has(.pos-sale) > .workspace-footer')).toMatch(
      /display: none/,
    );
  });

  it('scrolls only the product grid and the cart lines, and keeps the pay bar for phones', async () => {
    const fit = mediaBlock(await stylesheet('./pos-sale.css'), '(min-width: 600px) and (min-height: 600px)');
    expect(rule(fit, '.pos-workspace > .pos-sale .pos-sale-grid-wrap')).toMatch(
      /min-height: 0;.*overflow: hidden auto/s,
    );
    expect(rule(fit, '.pos-workspace > .pos-sale .pos-sale-lines')).toMatch(/overflow: hidden auto/);
    expect(rule(fit, '.pos-workspace > .pos-sale .pos-sale-mobilebar')).toMatch(/display: none/);
    // Quick actions are one compact row: no captions, four columns, never a second block.
    expect(rule(fit, '.pos-workspace > .pos-sale .pos-sale-quick-row small')).toMatch(/display: none/);
    expect(rule(fit, '.pos-workspace > .pos-sale .pos-sale-quick-row')).toMatch(
      /repeat\(4, minmax\(0, 1fr\)\)/,
    );
  });
});
