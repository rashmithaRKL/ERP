import { describe, expect, it } from 'vitest';
import type { Receipt } from './api';
import { snapshotLine, snapshotOf } from '../documents/snapshotFixture';
import { rollPageCss } from '../receivables/statement';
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
    expect(original).toContain('width: 72mm');
    expect(original).toContain('1,200.00');
    expect(original).toContain('Change');
    expect(original).toContain('Tax included');
    const copy = receiptHtml(receipt(true, '58'));
    expect(copy.match(/class="copy">COPY/g)).toHaveLength(2);
    expect(copy).toContain('width: 48mm');
    expect(paperWidth('x')).toBe(80);
  });

  it('fits the page to the receipt length and never turns it to landscape', () => {
    expect(receiptHtml(receipt(false, '80'))).toContain('name="receipt-page" content="72"');
    expect(receiptHtml(receipt(false, '58'))).toContain('name="receipt-page" content="48"');
    expect(rollPageCss(72, 480)).toBe('@page { size: 72mm 128mm; margin: 0; }');
    expect(rollPageCss(72, 100)).toBe('@page { size: 72mm 73mm; margin: 0; }');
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

  it('labels a repeated original attempt without changing the receipt number or the history copy', () => {
    const first = receipt(false, '80');
    const original = receiptHtml({ ...first, print_attempt: 1 });
    const retried = receiptHtml({ ...first, print_attempt: 2 });
    const copy = receiptHtml({ ...first, copy: true, print_attempt: 2 });
    expect(original).not.toContain('REPRINT');
    expect(retried).toContain('REPRINT · Attempt 2');
    expect(retried).toContain('Receipt FC-000042');
    expect(copy).toContain('COPY');
    expect(copy).not.toContain('REPRINT');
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

  it('V100: a reprint shows the seller, register texts, customer and tax code as on the original', () => {
    const base = receipt(true, '80');
    const html = receiptHtml({
      ...base,
      // The register, company and customer were changed after the sale.
      sale: {
        ...base.sale,
        id: 'sale-1',
        company: 'Renamed company',
        register_name: 'Renamed counter',
        header_text: 'New header line',
        customer_name: 'Renamed customer',
      },
      lines: [{ ...base.lines[0], id: 'line-1', tax_code: 'VAT-NEW' }],
      snapshot: snapshotOf({
        document_type: 'POS_SALE',
        document_id: 'sale-1',
        seller_name: 'Dex Demo Plastics (as sold)',
        register_code: 'FRONT',
        register_name: 'Front counter',
        receipt_header: 'Colombo 03\nVAT 123',
        receipt_footer: 'Goods once sold',
        party_name: 'Ceylon Foods Ltd',
        lines: [{ ...snapshotLine, line_id: 'line-1', tax_code: 'VAT-STD', tax_rate: 18 }],
      }),
    });
    for (const value of [
      'Dex Demo Plastics (as sold)',
      'Front counter (FRONT)',
      '<div>VAT 123</div>',
      'Customer: Ceylon Foods Ltd',
      'VAT-STD',
      'Goods once sold',
    ])
      expect(html).toContain(value);
    for (const value of [
      'Renamed company',
      'Renamed counter',
      'New header line',
      'Renamed customer',
      'VAT-NEW',
    ])
      expect(html).not.toContain(value);
  });

  it('V100: a walk-in return copy prints no customer line', () => {
    const html = returnReceiptHtml({
      return: { id: 'ret-1', kind: 'RETURN', number: 'FC-R000005', receipt_width: '80', customer_name: null },
      lines: [],
      refunds: [],
      snapshot: snapshotOf({
        document_type: 'POS_RETURN',
        document_id: 'ret-1',
        party_id: null,
        party_type: null,
        party_name: 'Walk-in customer',
      }),
    });
    expect(html).not.toContain('Customer:');
  });

  it('V100: a return copy shows the register and customer as on the return', () => {
    const html = returnReceiptHtml(
      {
        return: {
          kind: 'RETURN',
          number: 'FC-R000004',
          receipt_width: '80',
          total_amount: 10,
          tax_amount: 0,
          company: 'Renamed company',
          register_name: 'Renamed counter',
          customer_name: 'Renamed customer',
        },
        lines: [],
        refunds: [],
        snapshot: snapshotOf({
          document_type: 'POS_RETURN',
          seller_name: 'Dex Demo Plastics',
          register_code: 'FRONT',
          register_name: 'Front counter',
          party_name: 'Ceylon Foods Ltd',
        }),
      },
      true,
    );
    expect(html).toContain('Dex Demo Plastics');
    expect(html).toContain('Customer: Ceylon Foods Ltd');
    expect(html).not.toContain('Renamed');
  });
});
