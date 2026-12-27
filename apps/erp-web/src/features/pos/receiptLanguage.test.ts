import { describe, expect, it } from 'vitest';
import type { Receipt, ReturnReceipt } from './api';
import {
  drawerTicketHtml,
  receiptHtml,
  receiptPrinterTestHtml,
  returnReceiptHtml,
  warrantyRow,
} from './receipt';
import { RECEIPT_WORDS, receiptLanguage, receiptWords } from './receiptText';
import { englishLeft } from '../i18n/shopTesting';

const sale = (language: string | undefined, width = '80'): Receipt => ({
  copy: false,
  sale: {
    id: 's1',
    number: 'FC-000042',
    status: 'COMPLETED',
    company: 'Choice Of Collection',
    register_name: 'Front counter',
    register_code: 'FRONT',
    receipt_width: width,
    receipt_language: language ?? null,
    header_text: 'Nugegoda',
    footer_text: '',
    completed_at: '2026-12-12T04:30:00Z',
    cashier: 'Nadeesha',
    session_number: 'FC-S0007',
    business_date: '2026-12-12',
    customer_name: 'Ruwan',
    pickup_number: 'PU-0003',
    subtotal: 1180,
    discount_total: 100,
    tax_amount: 180,
    total_amount: 1080,
    change_amount: 20,
    prices_include_tax: true,
  },
  lines: [
    {
      description: 'Chocolate cake 1 kg',
      quantity: 1,
      unit: 'pcs',
      unit_price: 1180,
      amount: 1180,
      line_discount: 100,
      sale_discount: 0,
      tax_code: 'VAT-STD',
    },
  ],
  tenders: [{ name: 'Cash', type: 'CASH', amount: 1080, tendered: 1100 }],
  tax: [{ code: 'VAT-STD', net_amount: 1000, tax_amount: 180 }],
  returns: [],
});

const returned = (language: string): ReturnReceipt =>
  ({
    return: {
      id: 'r1',
      number: 'FC-R000003',
      kind: 'RETURN',
      company: 'Choice Of Collection',
      register_name: 'Front counter',
      register_code: 'FRONT',
      receipt_width: '58',
      receipt_language: language ?? null,
      header_text: '',
      footer_text: '',
      created_at: '2026-12-12T05:00:00Z',
      created_by_name: 'Nadeesha',
      sale_number: 'FC-000042',
      reason: 'Damaged box',
      tax_amount: 18,
      total_amount: 118,
    },
    lines: [{ description: 'Cupcake', quantity: 1, unit: 'pcs', gross_amount: 118, restock: 'QUARANTINE' }],
    refunds: [{ name: 'Cash', amount: 118 }],
    journal: [],
  }) as unknown as ReturnReceipt;

const words = (index: 0 | 1 | 2) => Object.values(RECEIPT_WORDS).map((w) => w[index]);

describe('receipt languages (V135)', () => {
  it('reads the register setting, English when missing or unknown', () => {
    expect(receiptLanguage('TA')).toBe('TA');
    expect(receiptLanguage('EN_SI')).toBe('EN_SI');
    expect(receiptLanguage(undefined)).toBe('EN');
    expect(receiptLanguage('si')).toBe('EN');
  });

  it('has Sinhala and Tamil for every receipt word, with the same placeholders', () => {
    const slots = (s: string) => (s.match(/\{\w+}/g) ?? []).sort().join();
    for (const [key, [en, si, ta]] of Object.entries(RECEIPT_WORDS)) {
      expect(si, key).toMatch(/[\u0D80-\u0DFF]/);
      expect(ta, key).toMatch(/[\u0B80-\u0BFF]/);
      expect(slots(si), key).toBe(slots(en));
      expect(slots(ta), key).toBe(slots(en));
    }
  });

  it('prints an English register exactly as before', () => {
    const html = receiptHtml(sale(undefined));
    expect(html).toContain('<html lang="en">');
    expect(html).toContain('Receipt FC-000042');
    expect(html).toContain('12 Dec 2026, 10:00');
    expect(html).toContain('Customer: Ruwan');
    expect(html).toContain('VAT-STD on 1,000.00');
    expect(html).toContain('Thank you');
    expect(html).toContain('font: 12px/1.35');
    expect(html).not.toMatch(/[\u0D80-\u0DFF\u0B80-\u0BFF]/);
  });

  it('prints a Sinhala receipt with Sinhala words, digits-only dates and room for the vowel signs', () => {
    const html = receiptHtml(sale('SI'));
    expect(html).toContain('<html lang="si">');
    expect(html).toContain('රිසිට්පත FC-000042');
    expect(html).toContain('පාරිභෝගිකයා: Ruwan');
    expect(html).toContain('මුළු මුදල');
    expect(html).toContain('ඉතිරිය');
    expect(html).toContain('1,000.00 මත VAT-STD');
    expect(html).toContain('ලබා ගැනීම PU-0003');
    expect(html).toContain('12/12/2026, 10:00');
    expect(html).toContain('font: 13px/1.5');
    expect(html).toContain("'Noto Sans Sinhala'");
    expect(html).toContain('ස්තූතියි');
    // The document title only names the print job in the printer queue; the paper carries the body.
    const body = html.slice(html.indexOf('<body>'));
    for (const english of ['Receipt', 'Customer:', 'Subtotal', 'TOTAL', 'Change', 'Thank you', 'discount'])
      expect(body).not.toContain(english);
  });

  it('prints a Tamil receipt and a Tamil return on 58 mm paper', () => {
    const html = receiptHtml(sale('TA', '58'));
    expect(html).toContain('<html lang="ta">');
    expect(html).toContain('ரசீது FC-000042');
    expect(html).toContain('மொத்தம்');
    expect(html).toContain('width: 48mm');
    expect(html).toContain('font: 11px/1.5');
    const back = returnReceiptHtml(returned('TA'), true);
    expect(back).toContain('திருப்பி அளிப்பு FC-R000003 ரசீது FC-000042 க்கு');
    expect(back).toContain('காரணம்: Damaged box');
    expect(back).toContain('பணத்திருப்பம்');
    expect(back).toContain('நகல்');
    expect(back).toContain('<title>Return FC-R000003</title>');
  });

  it('prints English with Sinhala beside it on a bilingual register', () => {
    const html = receiptHtml(sale('EN_SI'));
    expect(html).toContain('Receipt / රිසිට්පත FC-000042');
    expect(html).toContain('TOTAL / මුළු මුදල');
    expect(html).toContain('Thank you / ස්තූතියි');
    expect(html).not.toMatch(/[\u0B80-\u0BFF]/);
    const back = returnReceiptHtml(returned('EN_SI'));
    expect(back).toContain('Return / ආපසු භාරදීම FC-R000003');
  });

  it('keeps the receipt footer the shop wrote and escapes values inside translated words', () => {
    const custom = sale('SI');
    custom.sale.footer_text = 'Thank you, come again';
    expect(receiptHtml(custom)).toContain('Thank you, come again');
    expect(receiptWords('TA')('ofReceipt', { number: '<b>' })).toBe('ரசீது &lt;b&gt; க்கு');
  });

  it('translates the warranty line and the printer test, which always shows both scripts', () => {
    expect(warrantyRow({ warranty: { months: 12, ends_on: '2027-12-27' } } as never, 'SI')).toContain(
      'වගකීම මාස 12 2027-12-27 දක්වා',
    );
    const english = receiptPrinterTestHtml('Front counter', '80');
    expect(english).toContain('Receipt printer test');
    expect(english).toContain('සිංහල අකුරු · தமிழ் எழுத்துகள்');
    expect(english).toContain('Paper setting: 80 mm (72 mm printed)');
    const tamil = receiptPrinterTestHtml('Front counter', '58', 'TA');
    expect(tamil).toContain('ரசீது அச்சுப்பொறி சோதனை');
    expect(tamil).toContain('காகித அமைப்பு: 58 மி.மீ (48 மி.மீ அச்சிடப்படும்)');
    expect(drawerTicketHtml('Front counter', '80', 'DA-0001', 'SI')).toContain('ලාච්චු ක්‍රියාව DA-0001');
    expect(drawerTicketHtml('Front counter', '80', 'DA-0001')).toContain('Drawer activity DA-0001');
  });

  it.each(['SI', 'TA'])(
    'leaves no English word on the %s sale, return, drawer slip or printer test paper',
    (language) => {
      const paper = (html: string) => html.slice(html.indexOf('<body>'));
      for (const width of ['80', '58']) {
        const receipt = sale(language, width);
        expect(englishLeft(paper(receiptHtml(receipt)), receipt)).toEqual([]);
      }
      const back = returned(language);
      expect(englishLeft(paper(returnReceiptHtml(back, true)), back)).toEqual([]);
      expect(
        englishLeft(paper(drawerTicketHtml('Front counter', '80', 'DA-0001', language)), ['Front counter']),
      ).toEqual([]);
      // The printer test names the driver's own settings and the fonts to install, as the computer shows them.
      const driver = ['Front counter', 'None', 'open cash drawer', 'Noto Sans Sinhala', 'Noto Sans Tamil'];
      expect(englishLeft(paper(receiptPrinterTestHtml('Front counter', '58', language)), driver)).toEqual([]);
      expect(englishLeft(paper(receiptHtml(sale(undefined))), sale(undefined))).not.toEqual([]);
    },
  );

  it('keeps every receipt word distinct per language', () => {
    for (const index of [1, 2] as const) expect(new Set(words(index)).size).toBe(words(index).length);
  });
});
