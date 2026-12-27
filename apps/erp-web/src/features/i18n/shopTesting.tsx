import type { ReactNode } from 'react';
import { expect } from 'vitest';
import { loadShopCatalog, onMissingTranslation } from './catalog';
import { LocaleProvider } from './LocaleProvider';
import type { Locale } from './locale';

/**
 * V135 test helpers for the shop languages (used only by tests): render a screen in Sinhala or Tamil, collect every
 * word that language has no entry for, and find English words left in what the screen shows.
 */
export const SHOP_LOCALES = ['si-LK', 'ta-LK'] as const satisfies readonly Locale[];

export const loadShopLanguages = () => Promise.all(SHOP_LOCALES.map((locale) => loadShopCatalog(locale)));

/** Runs `render` and returns its result with the keys and status codes the language had no words for. */
export async function collectMissing<T>(
  render: () => T | Promise<T>,
): Promise<{ result: T; missing: string[] }> {
  const missing: string[] = [];
  onMissingTranslation((_locale, key) => missing.push(key));
  try {
    return { result: await render(), missing: [...new Set(missing)] };
  } finally {
    onMissingTranslation(null);
  }
}

/** Names that stay in Latin letters in every language, with the key names printed on the keyboard. */
const ALWAYS = new Set(['english', 'whatsapp', 'email', 'gmail', 'enter', 'esc']);

const ENTITIES: Record<string, string> = { amp: '&', lt: '<', gt: '>', quot: '"', nbsp: ' ' };
const decode = (s: string) =>
  s.replace(/&(#x?[0-9a-f]+|\w+);/gi, (m, e: string) =>
    e[0] === '#'
      ? String.fromCodePoint(e[1] === 'x' || e[1] === 'X' ? parseInt(e.slice(2), 16) : Number(e.slice(1)))
      : (ENTITIES[e] ?? m),
  );

/** Every word of every string in the test's data (product, customer and branch names stay as entered). */
function dataWords(data: unknown, out = new Set<string>()): Set<string> {
  if (typeof data === 'string')
    for (const w of data.match(/[A-Z]?[a-z]+|[A-Za-z]+/g) ?? []) out.add(w.toLowerCase());
  else if (Array.isArray(data)) data.forEach((d) => dataWords(d, out));
  else if (data && typeof data === 'object') Object.values(data).forEach((d) => dataWords(d, out));
  return out;
}

/**
 * The English words a Sinhala or Tamil screen still shows: lower-case Latin words of three letters or more in the text
 * and in the aria-label, title, placeholder and alt attributes, leaving out the test data's own words, codes (SKU,
 * LKR, BAKE-1) and brand names.
 */
export function englishLeft(html: string, data: unknown = []): string[] {
  const own = dataWords(data);
  const body = html.replace(/<(style|script|title|kbd)[^>]*>[\s\S]*?<\/\1>/gi, ' ');
  const shown: string[] = [];
  for (const m of body.matchAll(/\s(?:aria-label|title|placeholder|alt)="([^"]*)"/g)) shown.push(m[1]);
  shown.push(body.replace(/<[^>]*>/g, ' '));
  const words = new Set<string>();
  for (const text of shown.map(decode))
    for (const w of text.match(/(?<![A-Za-z])[A-Za-z][a-z]{2,}(?![A-Za-z])/g) ?? [])
      if (!own.has(w.toLowerCase()) && !ALWAYS.has(w.toLowerCase())) words.add(w);
  return [...words].sort();
}

/**
 * Renders `node` in `locale` through the test's own `render` (its providers and seeded queries) and expects no missing
 * word and no English left; the same screen in English must show English words, so the check can fail.
 */
export async function expectTranslated(
  locale: Locale,
  node: ReactNode,
  render: (node: ReactNode) => string | Promise<string>,
  data: unknown = [],
) {
  const { result: html, missing } = await collectMissing(() =>
    render(<LocaleProvider locale={locale}>{node}</LocaleProvider>),
  );
  expect(missing).toEqual([]);
  expect(englishLeft(html, data)).toEqual([]);
  expect(englishLeft(await render(node), data)).not.toEqual([]);
  return html;
}
