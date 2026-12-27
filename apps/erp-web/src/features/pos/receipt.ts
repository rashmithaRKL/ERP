import { fmt, num, text } from '../../lib/format';
import { posAmount } from './money';
import { escapeHtml } from '../receivables/statement';
import { withSnapshotLines, withSnapshotRegister } from '../documents/snapshot';
import type { Rec, Receipt, ReturnReceipt } from './api';
import { tenderVerificationNote } from './bankTransfer';

/**
 * Printable till receipts (V84) for 80 mm and 58 mm roll printers: the register's header and footer text, the lines,
 * the tax summary per code, the tenders with change, and "COPY" on every reprint. Values are escaped; the document is
 * printed from a hidden frame (`printHtml`). V100: the seller, register texts, customer and tax codes come from the
 * receipt's snapshot, so a reprint matches the original even after the register or the customer changed.
 */

const amount = (value: unknown) => escapeHtml(posAmount(value));
const quantity = (value: unknown) => escapeHtml(fmt(value, 6));
const when = (value: unknown) => {
  const raw = text(value);
  if (!raw) return '';
  const d = new Date(raw);
  if (Number.isNaN(d.getTime())) return escapeHtml(raw);
  return escapeHtml(
    d.toLocaleString('en-GB', {
      timeZone: 'Asia/Colombo',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
    }),
  );
};
const lines = (value: unknown) =>
  text(value)
    .split(/\r?\n/)
    .filter((l) => l.trim())
    .map((l) => `<div>${escapeHtml(l)}</div>`)
    .join('');

/** Paper width in millimetres: the register's setting, 80 by default. */
export const paperWidth = (value: unknown) => (text(value) === '58' ? 58 : 80);

/**
 * What a roll printer actually prints on: 72 mm of 80 mm paper (Xprinter XP-80A and most 80 mm printers, 576 dots at
 * 203 dpi) and 48 mm of 58 mm paper. The receipt is laid out to exactly this width with no page margin, so nothing is
 * cut off on the right whether the driver's paper is "80(72.1)" or a full 80 mm.
 */
export const printableWidth = (paper: number) => (paper === 58 ? 48 : 72);

function page(title: string, width: number, body: string) {
  const font = width === 58 ? 10 : 12;
  return `<!doctype html><html><head><meta charset="utf-8"><title>${escapeHtml(title)}</title><style>
@page { margin: 0; }
* { box-sizing: border-box; -webkit-print-color-adjust: exact; print-color-adjust: exact; }
html { background: #fff; }
body { margin: 0; padding: 0 1mm; width: ${printableWidth(width)}mm; font: ${font}px/1.35 'Lucida Console', Consolas, 'Courier New', ui-monospace, monospace; color: #000; overflow-wrap: anywhere; }
.center { text-align: center; }
.big { font-size: ${font + 4}px; font-weight: 700; }
.copy { margin: 4px 0; padding: 2px 0; border: 2px solid #000; text-align: center; font-weight: 700; letter-spacing: 4px; }
.rule { border-top: 1px dashed #000; margin: 5px 0; }
table { width: 100%; border-collapse: collapse; }
td { vertical-align: top; padding: 1px 0; }
td.n { text-align: right; white-space: nowrap; padding-left: 4px; }
.sub td { font-size: ${font - 1}px; }
.total td { font-weight: 700; font-size: ${font + 2}px; }
small { display: block; }
.ruler { display: flex; justify-content: space-between; border: 1px solid #000; border-width: 0 2px; padding: 0 1mm; }
.feed { height: 12mm; }
</style></head><body>${body}<div class="feed"></div></body></html>`;
}

function header(company: unknown, register: unknown, headerText: unknown) {
  return `<div class="center"><div class="big">${escapeHtml(company)}</div>${lines(headerText)}<div>${escapeHtml(register)}</div></div>`;
}

/**
 * The register's test print: the paper setting, a ruler across the printable width (both ends must print, else the
 * driver's paper size or margins are wrong) and the cash-drawer note (a browser cannot open the drawer itself).
 */
export function receiptPrinterTestHtml(register: unknown, receiptWidth: unknown): string {
  const width = paperWidth(receiptWidth);
  return page(
    'POS printer test',
    width,
    `${header('Receipt printer test', register, '')}
<div class="rule"></div><div>Paper setting: ${width} mm (${printableWidth(width)} mm printed)</div>
<div class="ruler"><span>|&lt;</span><span>${printableWidth(width)} mm</span><span>&gt;|</span></div>
<div>Both ends of the line above must print. If one is cut off, set the printer's paper to ${width} mm and the margins to None.</div>
<div class="rule"></div><div>Cash drawer: turn on "open cash drawer" in the printer driver to open it with every receipt.</div>`,
  );
}

export function drawerTicketHtml(register: unknown, receiptWidth: unknown, number: string): string {
  return page(
    'Cash drawer slip',
    paperWidth(receiptWidth),
    `${header('Cash drawer slip', register, '')}
<div class="rule"></div><div>Drawer activity ${escapeHtml(number)}</div><div>No sale</div>`,
  );
}

function totalsRow(label: string, value: unknown, cls = '') {
  return `<tr class="${cls}"><td>${escapeHtml(label)}</td><td class="n">${amount(value)}</td></tr>`;
}

/** V112/V122: the units sold on a line, by their own codes (IMEI for phones). */
export function serialRow(line: Rec): string {
  const serials = (line as { serials?: unknown }).serials;
  if (!Array.isArray(serials) || !serials.length) return '';
  const label = line.serial_format === 'IMEI' ? 'IMEI' : 'Code';
  return `<tr class="sub"><td colspan="2">&nbsp; ${label}: ${serials.map((s) => escapeHtml(String(s))).join(', ')}</td></tr>`;
}

/** V133: the warranty registered on a line's units ("Warranty 12 months (manufacturer) until 2027-12-27"). */
export function warrantyRow(line: Rec): string {
  const w = (line as { warranty?: { months?: unknown; type?: unknown; ends_on?: unknown } | null }).warranty;
  if (!w || !num(w.months)) return '';
  const months = num(w.months);
  const type = w.type ? ` (${escapeHtml(String(w.type).toLowerCase())})` : '';
  const until = w.ends_on ? ` until ${escapeHtml(w.ends_on)}` : '';
  return `<tr class="sub"><td colspan="2">&nbsp; Warranty ${months} ${months === 1 ? 'month' : 'months'}${type}${until}</td></tr>`;
}

/** A sale receipt with COPY for receipt history or REPRINT for a repeat attempt at the original. */
export function receiptHtml(receipt: Receipt): string {
  const s = withSnapshotRegister(receipt.sale, receipt.snapshot);
  const width = paperWidth(s.receipt_width);
  const attempt = receipt.print_attempt ?? 0;
  const mark = receipt.offline
    ? 'OFFLINE SALE · WILL SYNC'
    : receipt.copy
      ? 'COPY'
      : attempt > 1
        ? `REPRINT · Attempt ${escapeHtml(attempt)}`
        : '';
  const copy = mark ? `<div class="copy">${mark}</div>` : '';
  const voided = s.status === 'VOIDED' ? '<div class="copy">VOIDED</div>' : '';
  const items = withSnapshotLines(receipt.lines, receipt.snapshot, receipt.sale.id)
    .map((l: Rec) => {
      const discount = num(l.line_discount) + num(l.sale_discount);
      return `<tr><td colspan="2">${escapeHtml(l.description)}${l.sku ? ` <small>${escapeHtml(l.sku)}</small>` : ''}</td></tr>
<tr class="sub"><td>${quantity(l.quantity)} ${escapeHtml(l.unit)} × ${amount(l.unit_price)}${l.tax_code ? ` ${escapeHtml(l.tax_code)}` : ''}</td><td class="n">${amount(l.amount)}</td></tr>${
        discount ? `<tr class="sub"><td>&nbsp; discount</td><td class="n">-${amount(discount)}</td></tr>` : ''
      }${serialRow(l)}${warrantyRow(l)}`;
    })
    .join('');
  const tax = receipt.tax
    .map(
      (t: Rec) =>
        `<tr class="sub"><td>${escapeHtml(t.code)} on ${amount(t.net_amount)}</td><td class="n">${amount(t.tax_amount)}</td></tr>`,
    )
    .join('');
  const tenders = receipt.tenders
    .map((t: Rec) => {
      const detail = [
        t.card_last4 ? `**** ${text(t.card_last4)}` : '',
        text(t.reference),
        text(t.approval_code),
        tenderVerificationNote(t),
      ]
        .filter(Boolean)
        .join(' ');
      const given = t.type === 'CASH' && num(t.tendered) ? num(t.tendered) : num(t.amount);
      return `<tr><td>${escapeHtml(t.name)}${detail ? ` <small>${escapeHtml(detail)}</small>` : ''}</td><td class="n">${amount(given)}</td></tr>`;
    })
    .join('');
  const customer = s.customer_name
    ? `<div>Customer: ${escapeHtml(s.customer_name)}</div>${s.invoice_number ? `<div>Invoice ${escapeHtml(s.invoice_number)}</div>` : ''}`
    : '';
  const body = `${header(s.company, `${text(s.register_name)} (${text(s.register_code)})`, s.header_text)}
<div class="rule"></div>
<div>Receipt ${escapeHtml(s.number)}</div>
<div>${when(s.completed_at)} · ${escapeHtml(s.cashier)}</div>
<div>Session ${escapeHtml(s.session_number)} · business date ${escapeHtml(s.business_date)}</div>
${customer}${s.pickup_number ? `<div>Pickup ${escapeHtml(s.pickup_number)}</div>` : ''}${copy}${voided}
<div class="rule"></div>
<table>${items}</table>
<div class="rule"></div>
<table>
${totalsRow('Subtotal', s.subtotal)}
${num(s.discount_total) ? totalsRow('Discounts', -num(s.discount_total)) : ''}
${totalsRow(s.prices_include_tax ? 'Tax included' : 'Tax', s.tax_amount)}
${totalsRow('TOTAL', s.total_amount, 'total')}
</table>
<div class="rule"></div>
<table>${tenders}${num(s.change_amount) ? totalsRow('Change', s.change_amount) : ''}</table>
${tax ? `<div class="rule"></div><table>${tax}</table>` : ''}
${copy}
<div class="rule"></div>
<div class="center">${lines(s.footer_text) || 'Thank you'}</div>`;
  return page(`Receipt ${text(s.number)}`, width, body);
}

/** A return (or post-void) receipt: the returned lines and how the money went back. */
export function returnReceiptHtml(receipt: ReturnReceipt, copy = false): string {
  const r = withSnapshotRegister(receipt.return, receipt.snapshot);
  const width = paperWidth(r.receipt_width);
  const copyBanner = copy ? '<div class="copy">COPY</div>' : '';
  const title = r.kind === 'POST_VOID' ? 'Post-void' : 'Return';
  const items = withSnapshotLines(receipt.lines, receipt.snapshot, receipt.return.id)
    .map(
      (l: Rec) => `<tr><td colspan="2">${escapeHtml(l.description)}</td></tr>
<tr class="sub"><td>${quantity(l.quantity)} ${escapeHtml(l.unit)}${l.restock === 'QUARANTINE' ? ' · quarantine' : ''}</td><td class="n">-${amount(l.gross_amount)}</td></tr>`,
    )
    .join('');
  const refunds = receipt.refunds
    .map(
      (f: Rec) =>
        `<tr><td>${escapeHtml(f.name)}${f.receipt_number ? ` <small>${escapeHtml(f.receipt_number)}</small>` : ''}</td><td class="n">${amount(f.amount)}</td></tr>`,
    )
    .join('');
  const body = `${header(r.company, `${text(r.register_name)} (${text(r.register_code)})`, r.header_text)}
<div class="rule"></div>
<div class="big center">${title}</div>
<div>${title} ${escapeHtml(r.number)}${r.sale_number ? ` of receipt ${escapeHtml(r.sale_number)}` : ' (no receipt)'}</div>
<div>${when(r.created_at)} · ${escapeHtml(r.created_by_name)}</div>
${r.customer_name ? `<div>Customer: ${escapeHtml(r.customer_name)}</div>` : ''}
<div>Reason: ${escapeHtml(r.reason)}</div>
${copyBanner}
<div class="rule"></div>
<table>${items}</table>
<div class="rule"></div>
<table>${totalsRow('Tax', -num(r.tax_amount))}${totalsRow('REFUND', r.total_amount, 'total')}</table>
<div class="rule"></div>
<table>${refunds}</table>
${copyBanner}
<div class="rule"></div>
<div class="center">${lines(r.footer_text) || 'Thank you'}</div>`;
  return page(`${title} ${text(r.number)}`, width, body);
}
