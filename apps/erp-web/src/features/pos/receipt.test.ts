import { describe, expect, it } from 'vitest';
import type { Receipt } from './api';
import { paperWidth, receiptHtml, returnReceiptHtml } from './receipt';

const receipt = (copy: boolean, width: string): Receipt => ({
  copy,
  sale: {
    number: 'FC-000042',
    status: 'COMPLETED',
    company: 'Dex <Demo> Plastics',
    register_name: 'Front counter',
    register_code: 'FRONT',
    receipt_width: width,
    header_text: 'Colombo 03\nVAT 123',
    footer_text: '',
    completed_at: '2026-12-12T04:30:00Z',
    cashier: 'Ishara Gunawardena',
    session_number: 'FC-S0007',
    business_date: '2026-12-12',
    customer_name: null,
    subtotal: 1180,
    discount_total: 0,
    tax_amount: 180,
    total_amount: 1180,
    change_amount: 20,
    prices_include_tax: true,
  },
  lines: [
    {
      description: 'PET bottle 1L',
      sku: 'BT-1',
      quantity: 2.5,
      unit: 'pcs',
      unit_price: 472,
      amount: 1180,
      line_discount: 0,
      sale_discount: 0,
      tax_code: 'VAT-STD',
    },
  ],
  tenders: [{ name: 'Cash', type: 'CASH', amount: 1180, tendered: 1200 }],
  tax: [{ code: 'VAT-STD', net_amount: 1000, tax_amount: 180 }],
  returns: [],
});

describe('till receipts (V84)', () => {
  it('prints COPY on reprints only, escapes text and sizes the paper', () => {
    const original = receiptHtml(receipt(false, '80'));
    expect(original).not.toContain('COPY');
    expect(original).toContain('Dex &lt;Demo&gt; Plastics');
    expect(original).toContain('size: 80mm auto');
    expect(original).toContain('1,200.00');
    expect(original).toContain('Change');
    expect(original).toContain('Tax included');
    const copy = receiptHtml(receipt(true, '58'));
    expect(copy.match(/class="copy">COPY/g)).toHaveLength(2);
    expect(copy).toContain('size: 58mm auto');
    expect(paperWidth('x')).toBe(80);
  });

  it('prints every amount with two decimals', () => {
    const base = receipt(false, '80');
    const html = receiptHtml({
      ...base,
      sale: { ...base.sale, subtotal: 71.5, tax_amount: 10.9, total_amount: 71.5, change_amount: 28.5 },
      lines: [{ ...base.lines[0], quantity: 1, unit_price: 71.5, amount: 71.5 }],
      tenders: [{ name: 'Cash', type: 'CASH', amount: 71.5, tendered: 100 }],
    });
    expect(html).toContain('71.50');
    expect(html).toContain('28.50');
    expect(html).toContain('100.00');
    expect(html).not.toMatch(/\b71\.5(?!0)/);
    expect(html).not.toMatch(/\b28\.5(?!0)/);
  });

  it('prints a return with its refunds', () => {
    const html = returnReceiptHtml(
      {
        return: {
          kind: 'RETURN',
          number: 'FC-R000003',
          sale_number: 'FC-000042',
          reason: 'Damaged cap',
          receipt_width: '80',
          total_amount: 64,
          tax_amount: 9.76,
          company: 'Dex',
        },
        lines: [
          { description: 'PET bottle 1L', quantity: 2, unit: 'pcs', gross_amount: 64, restock: 'QUARANTINE' },
        ],
        refunds: [{ name: 'Cash', amount: 64 }],
      },
      true,
    );
    expect(html).toContain('Return FC-R000003 of receipt FC-000042');
    expect(html).toContain('quarantine');
    expect(html).toContain('COPY');
  });
});
