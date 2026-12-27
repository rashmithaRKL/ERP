import { dateIn, fmt, text } from '../../lib/format';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';
import { localeLanguage } from '../i18n/locale';
import type { Locale } from '../i18n/locale';
import { escapeHtml } from '../receivables/statement';

/** Where a note prints: an 80 mm roll printer at the counter (72 mm printable) or an A4 office printer. */
export type Paper = '80' | 'A4';

export type NoteLine = {
  name: string;
  sku?: string;
  uom: string;
  quantity: unknown;
  lot?: string | null;
  note?: string | null;
};

export type NoteInput = {
  title: string;
  number: string;
  company: string;
  from: { name: string; address?: string | null; phone?: string | null };
  to: { name: string; address?: string | null; phone?: string | null };
  day: string | null;
  reference?: string | null;
  lines: NoteLine[];
  by?: string | null;
  notes?: string | null;
  signatures: string[];
};

/** V135: Sinhala and Tamil letters fall back, glyph by glyph, to a system face that has them (as on the receipts). */
const SCRIPTS =
  "'Noto Sans Sinhala','Noto Sans Tamil','Nirmala UI','Iskoola Pota','Latha','Sinhala Sangam MN','Tamil Sangam MN'";

const page = (paper: Paper) =>
  paper === '80'
    ? `@page{size:80mm auto;margin:0}body{width:72mm;margin:0;padding:2mm 0;font:12px/1.35 ui-monospace,monospace,${SCRIPTS},monospace}`
    : `@page{size:A4;margin:16mm}body{margin:0;font:13px/1.45 system-ui,sans-serif,${SCRIPTS},sans-serif}`;

/**
 * The printable dispatch note of a branch transfer or the delivery note of a wholesale order: the company, from and to
 * with their addresses, the day, each line with its lot, and a signature line for each party. On 80 mm paper the
 * table becomes one line per product so nothing is cut off at 72 mm.
 */
export function noteHtml(input: NoteInput, paper: Paper, t: Translate = englishText, locale?: Locale) {
  const party = (label: string, p: NoteInput['from']) =>
    `<div class="party"><small>${label}</small><strong>${escapeHtml(p.name)}</strong>${
      p.address ? `<span>${escapeHtml(p.address)}</span>` : ''
    }${p.phone ? `<span>${escapeHtml(p.phone)}</span>` : ''}</div>`;
  const qty = (l: NoteLine) => `${fmt(l.quantity, 3)} ${escapeHtml(l.uom)}`;
  const rows =
    paper === '80'
      ? input.lines
          .map(
            (l) =>
              `<div class="row"><span>${escapeHtml(l.name)}${l.lot ? `<br><small>${escapeHtml(l.lot)}</small>` : ''}${
                l.note ? `<br><small>${escapeHtml(l.note)}</small>` : ''
              }</span><b>${qty(l)}</b></div>`,
          )
          .join('')
      : `<table><thead><tr><th>${t('Product')}</th><th>${t('SKU')}</th><th>${t('Lot')}</th><th class="n">${t(
          'Quantity',
        )}</th><th>${t('Note')}</th></tr></thead><tbody>${input.lines
          .map(
            (l) =>
              `<tr><td>${escapeHtml(l.name)}</td><td>${escapeHtml(l.sku)}</td><td>${escapeHtml(l.lot)}</td><td class="n">${qty(
                l,
              )}</td><td>${escapeHtml(l.note)}</td></tr>`,
          )
          .join('')}</tbody></table>`;
  return `<!doctype html><html lang="${localeLanguage(locale ?? 'en-LK')}"><head><meta charset="utf-8"><title>${escapeHtml(input.number)}</title><style>${page(
    paper,
  )}h1{font-size:1.25em;margin:0 0 .2em}.head{margin-bottom:.8em}.parties{display:flex;gap:1em;flex-wrap:wrap;margin:.6em 0}.party{display:flex;flex-direction:column;min-width:30%}.party small,.meta small{color:#555}.row{display:flex;justify-content:space-between;gap:.5em;border-bottom:1px dashed #999;padding:.25em 0}table{width:100%;border-collapse:collapse}th,td{border-bottom:1px solid #ccc;padding:.35em .4em;text-align:left}.n{text-align:right}.sign{display:flex;gap:1.5em;flex-wrap:wrap;margin-top:2.5em}.sign div{flex:1;min-width:40%;border-top:1px solid #000;padding-top:.25em}</style></head><body><div class="head"><h1>${escapeHtml(
    input.title,
  )} ${escapeHtml(input.number)}</h1><div class="meta"><strong>${escapeHtml(input.company)}</strong>${
    input.day ? ` · <small>${t('for')}</small> ${escapeHtml(dateIn(input.day, locale))}` : ''
  }${input.reference ? ` · ${escapeHtml(input.reference)}` : ''}</div></div><div class="parties">${party(
    t('Sent from'),
    input.from,
  )}${party(t('Sent to'), input.to)}</div>${rows}${
    input.notes ? `<p>${escapeHtml(input.notes)}</p>` : ''
  }${input.by ? `<p><small>${escapeHtml(t('Dispatched by {name}', { name: text(input.by) }))}</small></p>` : ''}<div class="sign">${input.signatures
    .map((s) => `<div>${escapeHtml(s)}</div>`)
    .join('')}</div></body></html>`;
}
