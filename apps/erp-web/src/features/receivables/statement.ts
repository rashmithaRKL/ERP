import { money, num, text } from '../../lib/format';
import type { Statement } from './api';
import { STATEMENT_TYPES } from './api';

/** The ageing buckets of `GET /receivables/customers` and of a statement, in display order. */
export const BUCKETS: [string, string][] = [
  ['not_due', 'Current'],
  ['days_1_30', '1–30 days'],
  ['days_31_60', '31–60 days'],
  ['days_61_90', '61–90 days'],
  ['days_over_90', 'Over 90 days'],
];

/** `2026-12-01` moved by `days` calendar days (plain date arithmetic, no time zone involved). */
export function shiftDate(iso: string, days: number): string {
  const [y, m, d] = iso.split('-').map(Number);
  const moved = new Date(Date.UTC(y, m - 1, d + days));
  return moved.toISOString().slice(0, 10);
}

/** `1 Dec 2026` (with the year, for statements that leave the screen). */
export const longDate = (iso: unknown) =>
  text(iso)
    ? new Date(`${text(iso).substring(0, 10)}T12:00:00`).toLocaleDateString('en-GB', {
        day: 'numeric',
        month: 'short',
        year: 'numeric',
      })
    : '';

/** The drawer a statement line opens. */
export type StatementTarget = 'invoice' | 'credit' | 'receipt' | 'refund' | 'writeOff';

/**
 * The drawer a statement line opens: the invoice, the credit note, the receipt (also for a reversal) or, since V46, the
 * refund or the write-off (also for their reversals).
 */
export function statementTarget(type: unknown): StatementTarget {
  if (type === 'REFUND' || type === 'REFUND_REVERSAL') return 'refund';
  if (type === 'WRITE_OFF' || type === 'WRITE_OFF_REVERSAL') return 'writeOff';
  return type === 'INVOICE' ? 'invoice' : type === 'CREDIT_NOTE' ? 'credit' : 'receipt';
}

const ESCAPES: Record<string, string> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;',
};
/** Text safe to place in HTML element content or a quoted attribute. */
export const escapeHtml = (value: unknown) => text(value).replace(/[&<>"']/g, (c) => ESCAPES[c]);

/** An amount column of the printed statement: blank for zero. */
const cell = (value: unknown) => (num(value) ? escapeHtml(money(value)) : '');

/**
 * A self-contained, printable HTML document of a customer statement (company, customer, period, opening balance,
 * every document with its running balance, closing balance and the ageing at the end date). Every value is escaped.
 */
export function statementHtml(st: Statement, company: string): string {
  const c = st.customer;
  const rows = st.lines
    .map(
      (l) =>
        `<tr><td>${escapeHtml(longDate(l.date))}</td><td>${escapeHtml(l.number)}</td><td>${escapeHtml(
          STATEMENT_TYPES[text(l.type)] ?? text(l.type),
        )}</td><td>${escapeHtml(l.description)}${l.reference ? ` <small>${escapeHtml(l.reference)}</small>` : ''}</td><td class="n">${cell(
          l.debit,
        )}</td><td class="n">${cell(l.credit)}</td><td class="n">${escapeHtml(money(l.balance))}</td></tr>`,
    )
    .join('');
  const ageing = st.ageing
    ? `<h2>Ageing at ${escapeHtml(longDate(st.to))}</h2><table><thead><tr>${BUCKETS.map(
        ([, label]) => `<th class="n">${escapeHtml(label)}</th>`,
      ).join(
        '',
      )}<th class="n">Unapplied payments</th><th class="n">Balance</th></tr></thead><tbody><tr>${BUCKETS.map(
        ([key]) => `<td class="n">${escapeHtml(money(st.ageing?.[key]))}</td>`,
      ).join(
        '',
      )}<td class="n">${escapeHtml(money(st.ageing.unapplied))}</td><td class="n"><strong>${escapeHtml(
        money(st.ageing.balance),
      )}</strong></td></tr></tbody></table>`
    : '';
  const address = text(c.billing_address);
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Statement ${escapeHtml(c.name)} ${escapeHtml(
    st.to,
  )}</title><style>
body{font:12px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif;color:#1d2433;margin:24px}
h1{font-size:20px;margin:0 0 2px}h2{font-size:13px;margin:22px 0 6px}
.head{display:flex;justify-content:space-between;gap:24px;margin-bottom:18px}
.head p{margin:2px 0;color:#4a5263}table{width:100%;border-collapse:collapse}
th,td{text-align:left;padding:5px 6px;border-bottom:1px solid #dfe3ea;vertical-align:top}
th{font-size:11px;color:#4a5263;font-weight:600}.n{text-align:right;white-space:nowrap;font-variant-numeric:tabular-nums}
small{color:#5d6576}tfoot td{font-weight:700;border-bottom:0;border-top:2px solid #1d2433}
@media print{body{margin:0}}
</style></head><body><div class="head"><div><h1>Customer statement</h1><p>${escapeHtml(company)}</p></div><div><p><strong>${escapeHtml(
    c.name,
  )}</strong></p>${address ? `<p>${escapeHtml(address)}</p>` : ''}${
    c.tax_id ? `<p>Tax ID ${escapeHtml(c.tax_id)}</p>` : ''
  }<p>${escapeHtml(longDate(st.from))} to ${escapeHtml(longDate(st.to))}</p></div></div><table><thead><tr><th>Date</th><th>Document</th><th>Type</th><th>Description</th><th class="n">Debit</th><th class="n">Credit</th><th class="n">Balance</th></tr></thead><tbody><tr><td>${escapeHtml(
    longDate(st.from),
  )}</td><td></td><td></td><td>Opening balance</td><td></td><td></td><td class="n">${escapeHtml(
    money(st.opening),
  )}</td></tr>${rows}</tbody><tfoot><tr><td>${escapeHtml(
    longDate(st.to),
  )}</td><td></td><td></td><td>Closing balance</td><td class="n">${escapeHtml(money(st.debits))}</td><td class="n">${escapeHtml(
    money(st.credits),
  )}</td><td class="n">${escapeHtml(money(st.closing))}</td></tr></tfoot></table>${ageing}</body></html>`;
}

/**
 * The page of a roll receipt: exactly as long as its content, so a driver with a fixed page neither splits the receipt
 * nor feeds blank paper. Never shorter than it is wide, or the browser would turn the page to landscape.
 */
export function rollPageCss(width: number, heightPx: number) {
  const height = Math.max(width + 1, Math.ceil((heightPx * 25.4) / 96) + 1);
  return `@page { size: ${width}mm ${height}mm; margin: 0; }`;
}

function fitRollPage(doc: Document) {
  const width = Number(doc.querySelector('meta[name="receipt-page"]')?.getAttribute('content'));
  if (!width) return;
  const style = doc.createElement('style');
  style.textContent = rollPageCss(width, doc.body.getBoundingClientRect().height);
  doc.head.append(style);
}

/**
 * Prints an HTML document through a hidden same-origin frame, so only the document is printed (not the app shell or
 * the drawer around it). The frame is removed once printing finishes.
 */
export function printHtml(html: string) {
  const frame = document.createElement('iframe');
  frame.setAttribute('aria-hidden', 'true');
  frame.tabIndex = -1;
  frame.style.cssText = 'position:fixed;right:0;bottom:0;width:0;height:0;border:0';
  frame.onload = () => {
    const win = frame.contentWindow;
    if (!win) return;
    const cleanup = () => setTimeout(() => frame.remove(), 500);
    win.addEventListener('afterprint', cleanup, { once: true });
    fitRollPage(win.document);
    win.focus();
    win.print();
    // Browsers without afterprint in frames: remove after a generous delay (print() blocks while the dialog is open).
    setTimeout(() => frame.isConnected && frame.remove(), 60000);
  };
  frame.srcdoc = html;
  document.body.appendChild(frame);
}
