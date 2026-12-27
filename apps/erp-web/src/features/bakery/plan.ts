import { fmt, num, text } from '../../lib/format';
import { escapeHtml } from '../receivables/statement';
import type { Margin, MarginPoint, PlanView, Suggestion } from './api';
import { englishText } from '../i18n/catalog';
import { localeLanguage } from '../i18n/locale';
import type { Locale } from '../i18n/locale';
import type { Translate } from '../i18n/LocaleProvider';

/** A quantity as the baker reads it: whole pieces, up to three decimals otherwise. */
export const qty = (value: unknown, uom?: unknown) =>
  `${fmt(value, text(uom) === 'pcs' ? 0 : 3)}${uom ? ` ${text(uom)}` : ''}`;

/** Rows grouped by their `section`, in first-seen order (the server sends section then name order). */
export function bySection<T extends { section: string }>(
  rows: T[],
  t: Translate = englishText,
): { section: string; rows: T[] }[] {
  const groups: { section: string; rows: T[] }[] = [];
  for (const row of rows) {
    const section = row.section || t('Other');
    const group = groups.find((g) => g.section === section);
    if (group) group.rows.push(row);
    else groups.push({ section, rows: [row] });
  }
  return groups;
}

/** The quantities the plan opens with: the confirmed plan's, else the suggestions (as strings for the inputs). */
export function startingQuantities(view: PlanView | undefined): Record<string, string> {
  const out: Record<string, string> = {};
  if (!view) return out;
  if (view.plan) for (const line of view.plan.lines) out[line.item_id] = text(num(line.planned_quantity));
  else for (const s of view.suggestions) out[s.item_id] = text(num(s.suggested_quantity));
  return out;
}

/** A quantity input is valid when empty-free, not negative and, for pieces, whole. */
export function validQuantity(value: string, uom: string) {
  if (value.trim() === '' || !/^\d+(\.\d{1,6})?$/.test(value.trim())) return false;
  return uom !== 'pcs' || Number.isInteger(Number(value));
}

/** The `POST /bakery/plans` body: every suggested product with the planner's quantity. */
export function confirmBody(view: PlanView, quantities: Record<string, string>, notes: string) {
  return {
    date: view.date,
    warehouseId: view.warehouse_id,
    notes,
    lines: view.suggestions.map((s) => ({ itemId: s.item_id, quantity: quantities[s.item_id] ?? '0' })),
    version: view.plan?.version ?? null,
  };
}

/** Lines changed from the suggestion, for the "edited" marker. */
export function edited(view: PlanView, quantities: Record<string, string>, itemId: string) {
  const s = view.suggestions.find((x) => x.item_id === itemId);
  return !!s && num(quantities[itemId]) !== num(s.suggested_quantity);
}

const plain = (value: unknown) => String(num(value));

/**
 * V135: the suggestion's reasoning in the screen's language, rebuilt from the fields the server sends with its English
 * `reason` (which the English screen keeps as it is). Heavy-waste days are not sent separately and are left out here.
 */
export function planReason(s: Suggestion, date: string, t: Translate, locale: Locale): string {
  const parts: string[] = [];
  const weekday = new Date(`${date}T12:00:00Z`).toLocaleDateString(locale, {
    weekday: 'short',
    timeZone: 'UTC',
  });
  if (s.status === 'NO_HISTORY') parts.push(t('No sales history'));
  else {
    const average = plain(s.weekday_average);
    parts.push(
      s.history_days === 1
        ? t('Avg {weekday} {quantity} (1 day)', { weekday, quantity: average })
        : t('Avg {weekday} {quantity} ({days} days)', { weekday, quantity: average, days: s.history_days }),
    );
    if (s.trimmed_days > 0)
      parts.push(
        s.trimmed_days === 1
          ? t('1 unusual day left out')
          : t('{count} unusual days left out', { count: s.trimmed_days }),
      );
    const trend = num(s.trend_pct);
    if (trend !== 0) parts.push(t('trend {trend}%', { trend: (trend > 0 ? '+' : '') + plain(trend) }));
  }
  if (num(s.day_multiplier) !== 1 && num(s.day_multiplier) !== 0)
    parts.push(t('day ×{multiplier}', { multiplier: plain(s.day_multiplier) }));
  if (s.status === 'AVAILABLE' && num(s.buffer_pct) > 0)
    parts.push(t('buffer {buffer}%', { buffer: plain(s.buffer_pct) }));
  if (num(s.orders_quantity) > 0) parts.push(t('orders {quantity}', { quantity: plain(s.orders_quantity) }));
  if (num(s.on_hand) > 0) parts.push(t('on hand {quantity}', { quantity: plain(s.on_hand) }));
  return `${parts.join(' · ')} → ${t('bake {quantity}', { quantity: plain(s.suggested_quantity) })}`;
}

export type SheetLine = { section: string; name: string; uom: string; quantity: unknown; note?: string };

/**
 * The baker's sheet: an A4 page in large type, one block per section (bread, short eats, cakes…), the quantity to bake
 * first so it reads from across the bakery, with a tick box per line. Products with nothing to bake are left out.
 * Every value is escaped. V135: the sheet's own words and the date follow the screen's language (`t`, `locale`); the
 * product and section names are the shop's data. It prints through the browser, so Sinhala and Tamil use system fonts.
 */
export function bakerSheetHtml(
  sheet: {
    business: string;
    date: string;
    label?: string | null;
    number?: string | null;
    lines: SheetLine[];
  },
  t: Translate = englishText,
  locale: Locale = 'en-LK',
) {
  const lines = sheet.lines.filter((l) => num(l.quantity) > 0);
  const language = localeLanguage(locale);
  const day = new Date(`${sheet.date}T12:00:00`).toLocaleDateString(language === 'en' ? 'en-GB' : locale, {
    weekday: 'long',
    day: 'numeric',
    month: 'long',
    year: 'numeric',
  });
  const blocks = bySection(lines, t)
    .map(
      (group) =>
        `<section><h2>${escapeHtml(group.section)}</h2><table><tbody>${group.rows
          .map(
            (l) =>
              `<tr><td class="q">${escapeHtml(fmt(l.quantity, l.uom === 'pcs' ? 0 : 3))}</td><td class="u">${escapeHtml(
                l.uom,
              )}</td><td class="n">${escapeHtml(l.name)}${l.note ? `<small>${escapeHtml(l.note)}</small>` : ''}</td><td class="t"></td></tr>`,
          )
          .join('')}</tbody></table></section>`,
    )
    .join('');
  const units = fmt(lines.reduce((total, l) => total + num(l.quantity), 0));
  return `<!doctype html><html lang="${language}"><head><meta charset="utf-8"><title>Bake sheet ${escapeHtml(sheet.date)}</title><style>
@page{size:A4;margin:14mm}
body{font:18px/1.35 system-ui,-apple-system,'Segoe UI','Noto Sans Sinhala','Iskoola Pota','Sinhala Sangam MN','Noto Sans Tamil','Latha','Tamil Sangam MN','Nirmala UI',sans-serif;color:#111;margin:0}
header{display:flex;justify-content:space-between;align-items:flex-end;border-bottom:3px solid #111;padding-bottom:8px;margin-bottom:10px}
h1{font-size:34px;margin:0}header p{margin:0;font-size:20px}
h2{font-size:24px;margin:16px 0 4px;padding:4px 8px;background:#eee;break-after:avoid}
section{break-inside:avoid}table{width:100%;border-collapse:collapse}
td{padding:7px 8px;border-bottom:1px solid #bbb;vertical-align:middle}
.q{font-size:32px;font-weight:800;text-align:right;width:3.5em;font-variant-numeric:tabular-nums}
.u{width:3em;color:#444}.n{font-size:22px;font-weight:600}.n small{display:block;font-size:14px;font-weight:400;color:#444}
.t{width:34px}.t:after{content:'';display:block;width:26px;height:26px;border:2px solid #111;border-radius:4px}
footer{margin-top:18px;font-size:14px;color:#444}
</style></head><body><header><div><h1>${escapeHtml(t('Bake sheet'))}</h1><p>${escapeHtml(sheet.business)}</p></div><div><p><strong>${escapeHtml(
    day,
  )}</strong></p>${sheet.label ? `<p>${escapeHtml(sheet.label)}</p>` : ''}${
    sheet.number ? `<p>${escapeHtml(sheet.number)}</p>` : ''
  }</div></header>${
    blocks || `<p>${escapeHtml(t('Nothing to bake.'))}</p>`
  }<footer>${escapeHtml(t('{products} products · {units} units', { products: lines.length, units }))}</footer></body></html>`;
}

export type MarginSort = 'margin' | 'margin-desc' | 'name' | 'cost';

/** Margins in the chosen order; products without a price (no margin) always last. */
export function sortMargins(products: Margin[], sort: MarginSort): Margin[] {
  const rows = [...products];
  const pct = (m: Margin) => (m.margin_pct == null ? null : num(m.margin_pct));
  rows.sort((a, b) => {
    if (sort === 'name') return a.name.localeCompare(b.name);
    if (sort === 'cost') return num(b.unit_cost) - num(a.unit_cost);
    const x = pct(a);
    const y = pct(b);
    if (x == null || y == null) return x == null ? (y == null ? 0 : 1) : -1;
    return sort === 'margin' ? x - y : y - x;
  });
  return rows;
}

/** SVG polyline points of the margin history (oldest left), scaled into `width` × `height`; '' under two points. */
export function sparkline(history: MarginPoint[], width = 80, height = 22) {
  const values = history.filter((p) => p.margin_pct != null).map((p) => num(p.margin_pct));
  if (values.length < 2) return '';
  const min = Math.min(...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  return values
    .map((v, i) => {
      const x = (i / (values.length - 1)) * width;
      const y = height - 2 - ((v - min) / span) * (height - 4);
      return `${x.toFixed(1)},${y.toFixed(1)}`;
    })
    .join(' ');
}
