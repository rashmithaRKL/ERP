import { beforeAll, describe, expect, it } from 'vitest';
import { POS_VIEWS } from '../pos/api';
import { posNavItems } from '../pos/shellNav';
import type { PosView } from '../pos/api';
import {
  catalogs,
  loadShopCatalog,
  shopCatalogLoaded,
  translate,
  translateKnown,
  translateStatus,
} from './catalog';
import si, { siAreas } from './shop/si';
import ta, { taAreas } from './shop/ta';
import { englishLeft } from './shopTesting';

const placeholders = (text: string) => (text.match(/\{\w+}/g) ?? []).sort();

/** Names, codes and formats that read the same in every language. */
const SAME_IN_EVERY_LANGUAGE = [
  'LankaPay',
  'SKU',
  'SKU: {sku}',
  'BOM',
  'SMS',
  '{count} SMS',
  'WhatsApp',
  'WhatsApp Cloud API',
  'PO {reference}',
  '07X XXX XXXX',
  'your-shop',
];

const languages = [
  { name: 'Sinhala', catalog: si, areas: siAreas, script: /[\u0D80-\u0DFF]/ },
  { name: 'Tamil', catalog: ta, areas: taAreas, script: /[\u0B80-\u0BFF]/ },
] as const;

describe('shop catalogs (V135)', () => {
  it('lists the same English keys and status codes in Sinhala and Tamil', () => {
    expect(Object.keys(ta.text).sort()).toEqual(Object.keys(si.text).sort());
    expect(Object.keys(ta.status).sort()).toEqual(Object.keys(si.status).sort());
    expect(Object.keys(si.text).length).toBeGreaterThan(1500);
    expect(Object.keys(taAreas)).toEqual(Object.keys(siAreas));
  });

  it.each(languages)(
    'keeps every placeholder and writes every $name word in its own script',
    ({ catalog, script }) => {
      for (const [key, value] of Object.entries(catalog.text)) {
        expect(value.trim(), key).toBe(value);
        expect(value, key).not.toBe('');
        expect(placeholders(value), key).toEqual(placeholders(key));
        if (SAME_IN_EVERY_LANGUAGE.includes(key)) continue;
        expect(value, key).not.toBe(key);
        expect(script.test(value), `${key} → ${value}`).toBe(true);
      }
      for (const [code, value] of Object.entries(catalog.status)) {
        expect(code).toBe(code.toUpperCase());
        expect(script.test(value), code).toBe(true);
      }
    },
  );

  it.each(languages)('keeps each $name word in one area file only', ({ areas }) => {
    const seen = new Map<string, string>();
    for (const [area, words] of Object.entries(areas))
      for (const key of Object.keys(words)) {
        expect(seen.get(key), `${key} in ${area}`).toBeUndefined();
        seen.set(key, area);
      }
  });

  it('covers every English interface message in Sinhala and Tamil', () => {
    const english = Object.keys(catalogs['en-LK']).sort();
    expect(Object.keys(catalogs['si-LK']).sort()).toEqual(english);
    expect(Object.keys(catalogs['ta-LK']).sort()).toEqual(english);
  });

  it('names every shop navigation item in Sinhala and Tamil', () => {
    const views = Object.keys(POS_VIEWS) as PosView[];
    const items = posNavItems(views, true);
    expect(items.length).toBeGreaterThan(10);
    for (const item of items) {
      expect(si.text[item.label], item.label).toBeTruthy();
      expect(ta.text[item.label], item.label).toBeTruthy();
    }
  });
});

describe('loading and looking up shop words', () => {
  beforeAll(() => Promise.all([loadShopCatalog('si-LK'), loadShopCatalog('ta-LK')]));

  it('loads each language once and fills placeholders in it', async () => {
    expect(shopCatalogLoaded('si-LK')).toBe(true);
    expect(shopCatalogLoaded('ta-LK')).toBe(true);
    await expect(loadShopCatalog('si-LK')).resolves.toBeUndefined();
    expect(translate('si-LK', 'Week of {date}', { date: '2026-12-21' })).toBe('2026-12-21 සතිය');
    expect(translate('ta-LK', 'Week of {date}', { date: '2026-12-21' })).toBe('2026-12-21 வாரம்');
    expect(translate('en-LK', 'Week of {date}', { date: '2026-12-21' })).toBe('Week of 2026-12-21');
  });

  it('shows status codes in the language, and English for a code it does not know', () => {
    expect(translateStatus('si-LK', 'READY')).toBe(si.status.READY);
    expect(translateStatus('ta-LK', 'in_transit')).toBe(ta.status.IN_TRANSIT);
    expect(translateStatus('en-LK', 'IN_TRANSIT')).toBe('in transit');
    expect(translateStatus('si-LK', 'SOMETHING_NEW')).toBe('something new');
  });

  it('looks up text from data only when the catalog has it', () => {
    expect(translateKnown('si-LK', 'Cake ready for pickup')).toBe(si.text['Cake ready for pickup']);
    expect(translateKnown('ta-LK', 'A label the shop typed')).toBeUndefined();
    expect(translateKnown('en-LK', 'A label the shop typed')).toBe('A label the shop typed');
  });

  it('finds English words left on a page, but not the data, codes, brand names or key caps', () => {
    const html =
      '<style>.a{font-family:Arial}</style><p title="Close">ඉතිරිය Nadeesha</p><kbd>Enter</kbd><p>SKU PS-BUN WhatsApp</p>';
    expect(englishLeft(html, { customer: 'Nadeesha' })).toEqual(['Close']);
    expect(englishLeft('<p>Rs. 1,200.00 · 12 pcs</p>', ['pcs'])).toEqual([]);
  });
});

describe('Sinhala and Tamil on a phone and at the till', () => {
  let css = '';
  beforeAll(async () => {
    // The stylesheet as written (Vitest turns CSS imports into empty modules); node:fs without @types/node.
    const fs = (await import(/* @vite-ignore */ 'node:' + 'fs')) as {
      readFileSync: (path: URL, encoding: 'utf8') => string;
    };
    css = fs.readFileSync(new URL('./i18n.css', import.meta.url), 'utf8').replaceAll('\r\n', '\n');
  });

  it('uses the system fonts of each script and downloads none', () => {
    expect(css).toMatch(/:root:lang\(si-LK\)[\s\S]*'Noto Sans Sinhala', 'Nirmala UI', 'Iskoola Pota'/);
    expect(css).toMatch(/:root:lang\(ta-LK\)[\s\S]*'Noto Sans Tamil', 'Nirmala UI', 'Latha'/);
    expect(css).not.toMatch(/@font-face|url\(/);
  });

  it('wraps long words in buttons, tiles and table cells instead of widening a 390 px screen or the till', () => {
    expect(css).toMatch(/:root:lang\(si-LK\) :is\(button, \.button, \.badge, th, td, label, dt, dd\)/);
    expect(css).toMatch(
      /:root:lang\(ta-LK\) :is\(button, \.button, \.badge, th, td, label, dt, dd\) \{\s*overflow-wrap: anywhere;/,
    );
    expect(css).toMatch(/letter-spacing: normal;/);
  });

  it('keeps the language buttons 44 px high on touch screens', () => {
    expect(css).toMatch(
      /@media \(pointer: coarse\) \{[\s\S]*\.language-switch button[\s\S]*min-height: 44px;/,
    );
  });
});
