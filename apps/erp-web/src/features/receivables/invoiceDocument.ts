import type { Row } from '../../lib/api';
import { fmt, num, text } from '../../lib/format';
import { INVOICE_STATUS } from './api';
import type { InvoiceDetail } from './api';
import { withSnapshotLines, withSnapshotParty } from '../documents/snapshot';
import { escapeHtml, longDate } from './statement';

const issuedStatuses = new Set(['POSTED', 'PARTLY_PAID', 'PAID', 'CREDITED']);

export const canPrintInvoice = (status: unknown) => issuedStatuses.has(text(status));

/** The selling unit matches the unit price. Show the base quantity as well for converted deliveries. */
export function lineQuantity(line: Row) {
  const factor = num(line.factor) || 1;
  const base = `${fmt(line.quantity, 3)} ${text(line.uom) || text(line.unit)}`;
  if (line.kind !== 'DELIVERY') return `${fmt(line.quantity, 3)} ${text(line.unit)}`;
  if (factor === 1 || text(line.unit) === text(line.uom)) return base;
  return `${fmt(num(line.quantity) / factor, 3)} ${text(line.unit)} (${base})`;
}

const figure = (value: unknown, fractionDigits = 2) =>
  escapeHtml(
    num(value).toLocaleString('en-LK', { minimumFractionDigits: 2, maximumFractionDigits: fractionDigits }),
  );

type InvoiceIssuer = { name: string; currency: string };

/**
 * A customer copy from recorded invoice amounts. A posted invoice prints the seller, customer, tax codes and rates of
 * its V100 snapshot, so a reprint matches what was issued; `issuer` (the current company) is the fallback without one.
 */
export function invoiceHtml(detail: InvoiceDetail, issuer: InvoiceIssuer): string {
  const { snapshot, taxes } = detail;
  const invoice = withSnapshotParty(detail.invoice, snapshot, {
    name: 'customer',
    address: 'billing_address',
    taxId: 'customer_tax_id',
    email: 'customer_email',
  });
  const lines = withSnapshotLines(detail.lines, snapshot, detail.invoice.id);
  const seller = text(snapshot?.seller_name) || issuer.name;
  const pricesIncludeTax = snapshot?.prices_include_tax ?? invoice.prices_include_tax;
  const number = escapeHtml(invoice.number);
  // Encode any nonstandard characters before putting the reference in a CSS string.
  const pageReference = text(invoice.number).replace(
    /[^\w -]/gu,
    (char) => `\\${char.codePointAt(0)!.toString(16)} `,
  );
  const currency = escapeHtml(text(snapshot?.currency) || issuer.currency);
  const rows = lines.map((line) => {
    const references = [line.delivery_reference, line.sales_order_number].filter(Boolean).map(escapeHtml);
    return `<tr>
  <td>${escapeHtml(line.description)}${references.length ? `<small>${references.join(' / ')}</small>` : ''}</td>
  <td class="number">${escapeHtml(lineQuantity(line))}</td>
  <td class="number">${figure(line.unit_price, 6)}${num(line.discount_pct) > 0 ? `<small>${escapeHtml(fmt(line.discount_pct, 6))}% discount</small>` : ''}</td>
  <td class="number">${figure(line.net_amount)}</td>
  <td class="number">${figure(line.tax_amount)}${line.tax_code ? `<small>${escapeHtml(line.tax_code)}${line.tax_rate == null ? '' : ` ${escapeHtml(fmt(line.tax_rate, 4))}%`}</small>` : ''}</td>
  <td class="number">${figure(line.gross_amount)}</td>
</tr>`;
  });
  const taxRows = taxes.map((tax) => {
    const code = [tax.code, tax.component].filter(Boolean).map(escapeHtml).join(' / ');
    return `<tr>
  <td>${code}</td><td class="number">${tax.rate == null ? '' : `${escapeHtml(fmt(tax.rate, 6))}%`}</td>
  <td class="number">${figure(tax.base)}</td><td class="number">${figure(tax.tax)}</td>
</tr>`;
  });

  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>Invoice ${number}</title>
<style>
  @page {
    size: A4;
    margin: 15mm;
    @bottom-left { content: "Invoice ${pageReference}"; font: 9pt system-ui, sans-serif; color: #444; }
    @bottom-right { content: "Page " counter(page) " of " counter(pages); font: 9pt system-ui, sans-serif; color: #444; }
  }
  * { box-sizing: border-box; }
  body { margin: 0; color: #182333; font: 10pt/1.45 system-ui, -apple-system, "Segoe UI", sans-serif; }
  h1, h2, p, dl, dd { margin: 0; }
  h1 { font-size: 24pt; line-height: 1.15; }
  h2 { font-size: 12pt; margin: 18px 0 6px; break-after: avoid; }
  header { border-bottom: 2px solid #182333; padding-bottom: 12px; margin-bottom: 16px; }
  .issuer { font-weight: 650; font-size: 12pt; margin-top: 4px; white-space: pre-line; overflow-wrap: anywhere; }
  .number { text-align: right; font-variant-numeric: tabular-nums; }
  .parties { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 20px; break-inside: avoid; }
  .parties h2 { margin-top: 0; }
  .address { white-space: pre-line; }
  .parties p, dd, td, th { overflow-wrap: anywhere; }
  dl { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 3px 15px; }
  dt { color: #414d5d; }
  dd { text-align: right; }
  table { border-collapse: collapse; width: 100%; table-layout: fixed; }
  thead { display: table-header-group; }
  tr { break-inside: avoid; }
  th, td { text-align: left; border-bottom: 1px solid #b7c0cc; padding: 6px 5px; vertical-align: top; }
  th { border-bottom: 2px solid #182333; font-size: 9pt; }
  small { display: block; color: #414d5d; font-size: 9pt; }
  .totals { margin: 16px 0 0 auto; width: min(290px, 100%); break-inside: avoid; }
  .totals .total { border-top: 2px solid #182333; padding-top: 5px; color: #182333; font-weight: 700; }
  .prices { margin: 6px 0; color: #414d5d; }
</style>
</head>
<body>
<header>
  <h1>Invoice ${number}</h1>
  <p class="issuer">${escapeHtml(seller)}</p>
</header>
<section class="parties">
  <div>
    <h2>Bill to</h2>
    <p><strong>${escapeHtml(invoice.customer)}</strong></p>
    ${invoice.billing_address ? `<p class="address">${escapeHtml(invoice.billing_address)}</p>` : ''}
    ${invoice.customer_tax_id ? `<p>Tax ID ${escapeHtml(invoice.customer_tax_id)}</p>` : ''}
  </div>
  <dl>
    <dt>Invoice date</dt><dd>${escapeHtml(longDate(invoice.invoice_date))}</dd>
    <dt>Due date</dt><dd>${escapeHtml(longDate(invoice.due_date))}</dd>
    <dt>Status</dt><dd>${escapeHtml(INVOICE_STATUS[text(invoice.status)])}</dd>
    ${invoice.customer_reference ? `<dt>Customer reference</dt><dd>${escapeHtml(invoice.customer_reference)}</dd>` : ''}
  </dl>
</section>
<h2>Items and charges (${currency})</h2>
${pricesIncludeTax ? '<p class="prices">Unit prices include tax.</p>' : ''}
<table>
  <colgroup><col style="width:30%"><col style="width:16%"><col style="width:15%"><col style="width:13%"><col style="width:12%"><col style="width:14%"></colgroup>
  <thead><tr><th scope="col">Description</th><th scope="col" class="number">Quantity</th><th scope="col" class="number">Unit price</th><th scope="col" class="number">Net</th><th scope="col" class="number">Tax</th><th scope="col" class="number">Total</th></tr></thead>
  <tbody>${rows.join('')}</tbody>
</table>
${
  taxRows.length
    ? `<h2>Tax breakdown (${currency})</h2>
<table>
  <colgroup><col style="width:40%"><col style="width:14%"><col style="width:23%"><col style="width:23%"></colgroup>
  <thead><tr><th scope="col">Code / component</th><th scope="col" class="number">Rate</th><th scope="col" class="number">Taxable amount</th><th scope="col" class="number">Tax</th></tr></thead>
  <tbody>${taxRows.join('')}</tbody>
</table>`
    : ''
}
<dl class="totals">
  <dt>Net</dt><dd class="number">${figure(invoice.net_amount)}</dd>
  <dt>Tax</dt><dd class="number">${figure(invoice.tax_amount)}</dd>
  <dt class="total">Invoice total (${currency})</dt><dd class="total number">${figure(invoice.gross_amount)}</dd>
</dl>
</body>
</html>`;
}
