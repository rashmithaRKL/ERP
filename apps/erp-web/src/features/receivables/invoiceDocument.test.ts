import { describe, expect, it } from 'vitest';
import type { InvoiceDetail } from './api';
import { snapshotLine, snapshotOf } from '../documents/snapshotFixture';
import { canPrintInvoice, invoiceHtml } from './invoiceDocument';

const detail: InvoiceDetail = {
  invoice: {
    id: 'inv-demo',
    number: 'CI-123',
    status: 'PARTLY_PAID',
    customer: 'West & East <Pvt>',
    customer_reference: '<script>customer reference</script>',
    billing_address: '12 Main Street\nColombo',
    customer_tax_id: 'TIN-0123',
    invoice_date: '2026-12-01',
    due_date: '2026-12-31',
    prices_include_tax: true,
    net_amount: '1234.50',
    tax_amount: '222.21',
    gross_amount: '1456.71',
    open_amount: '456.71',
    notes: 'private internal note',
  },
  lines: [
    {
      id: 'line-1',
      kind: 'DELIVERY',
      description: '10" cartons',
      sales_order_number: 'SO-321',
      delivery_reference: 'DO-654',
      quantity: 120,
      uom: 'pcs',
      unit: 'box',
      factor: 12,
      unit_price: '145.671',
      discount_pct: '1.5',
      net_amount: '1234.50',
      tax_amount: '222.21',
      gross_amount: '1456.71',
      tax_code: 'VAT',
    },
  ],
  taxes: [
    { id: 'tax-1', code: 'VAT', component: 'Standard & local', rate: 18, base: '1234.50', tax: '222.21' },
  ],
  preview: { error: 'unused preview' },
  creditNotes: [],
  allocations: [],
  returns: [],
  journal: [],
  activity: [],
};

const issuer = { name: 'DexLanka & Co.', currency: 'LKR' };

describe('customer invoice print document', () => {
  it('allows printing issued statuses only', () => {
    for (const status of ['POSTED', 'PARTLY_PAID', 'PAID', 'CREDITED'])
      expect(canPrintInvoice(status)).toBe(true);
    for (const status of ['DRAFT', 'CANCELLED', undefined]) expect(canPrintInvoice(status)).toBe(false);
  });

  it('prints the recorded original totals, the selling unit, and tax components', () => {
    const html = invoiceHtml(detail, issuer);
    for (const value of [
      '<title>Invoice CI-123</title>',
      '1 Dec 2026',
      '31 Dec 2026',
      'Partly paid',
      'Tax ID TIN-0123',
      '10 box (120 pcs)',
      'DO-654 / SO-321',
      '145.671',
      '1.5% discount',
      'Unit prices include tax.',
      'Standard &amp; local',
      '18%',
      'Invoice total (LKR)',
      '>1,456.71<',
    ]) {
      expect(html).toContain(value);
    }
    for (const value of ['>456.71<', 'private internal note', 'unused preview'])
      expect(html).not.toContain(value);
  });

  it('escapes customer, issuer and line data for the same-origin print frame', () => {
    const html = invoiceHtml(detail, issuer);
    expect(html).toContain('West &amp; East &lt;Pvt&gt;');
    expect(html).toContain('DexLanka &amp; Co.');
    expect(html).toContain('10&quot; cartons');
    expect(html).toContain('&lt;script&gt;customer reference&lt;/script&gt;');
    expect(html).not.toContain('<script>');
    const unusualNumber = invoiceHtml(
      { ...detail, invoice: { ...detail.invoice, number: 'IN/<tag>' } },
      issuer,
    );
    expect(unusualNumber).toContain('Invoice IN/&lt;tag&gt;');
    expect(unusualNumber).toContain(String.raw`content: "Invoice IN\2f \3c tag\3e "`);
    expect(unusualNumber).not.toContain('<tag>');
  });

  it('omits absent optional sections and prints all supplied lines', () => {
    const lines = Array.from({ length: 100 }, (_, i) => ({
      id: String(i),
      kind: 'CHARGE',
      description: `Charge ${i + 1}`,
      unit: 'ea',
      quantity: 1,
    }));
    const html = invoiceHtml(
      {
        ...detail,
        invoice: { id: 'inv-demo-2', number: 'CI-124', status: 'PAID', prices_include_tax: false },
        lines,
        taxes: [],
      },
      issuer,
    );
    expect(html).not.toContain('Tax breakdown');
    expect(html).not.toContain('Customer reference');
    expect(html).not.toContain('Unit prices include tax.');
    expect(html).toContain('<td>Charge 1</td>');
    expect(html).toContain('<td>Charge 100</td>');
  });

  it('V100: reprints a posted invoice from its snapshot after the customer, company and tax code changed', () => {
    // The live records changed after posting: the row and the current company carry the new details.
    const html = invoiceHtml(
      {
        ...detail,
        invoice: {
          ...detail.invoice,
          customer: 'Renamed customer',
          billing_address: 'New road',
          customer_tax_id: 'TIN-NEW',
        },
        lines: [{ ...detail.lines[0], tax_code: 'VAT-NEW' }],
        snapshot: snapshotOf({
          document_id: 'inv-demo',
          party_name: 'Ceylon Foods Ltd',
          billing_address: '12 Galle Road\nColombo 03',
          tax_id: '114567890-7000',
          seller_name: 'DexLanka Foods (as posted)',
          lines: [{ ...snapshotLine, line_id: 'line-1', tax_code: 'VAT18', tax_rate: 18 }],
        }),
      },
      { name: 'Renamed company', currency: 'LKR' },
    );
    for (const value of [
      'Ceylon Foods Ltd',
      '12 Galle Road\nColombo 03',
      'Tax ID 114567890-7000',
      'DexLanka Foods (as posted)',
      '<small>VAT18 18%</small>',
    ])
      expect(html).toContain(value);
    for (const value of ['Renamed customer', 'New road', 'TIN-NEW', 'Renamed company', 'VAT-NEW'])
      expect(html).not.toContain(value);
  });

  it('V100: without a snapshot the copy keeps the invoice row and the current company', () => {
    const html = invoiceHtml({ ...detail, snapshot: null }, issuer);
    expect(html).toContain('West &amp; East &lt;Pvt&gt;');
    expect(html).toContain('DexLanka &amp; Co.');
    expect(html).toContain('<small>VAT</small>');
  });
});
