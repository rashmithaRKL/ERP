import { describe, expect, it } from 'vitest';
import type { Letter } from './api';
import { letterText, lettersHtml, mailtoHref } from './letters';

const letter = (overrides: Partial<Letter> = {}): Letter => ({
  id: 'l1',
  run_id: 'r1',
  run_number: 'DR-2026-0001',
  as_of: '2026-12-04',
  customer_id: 'c1',
  customer: 'Lanka Fresh Dairy',
  billing_address: '12 Lake Road\nKandy',
  email: 'accounts@lankafresh.example',
  level_no: 2,
  level_name: 'Second notice',
  subject: 'Second notice: payment overdue',
  body: 'Dear Lanka Fresh Dairy,\n\n- INV-1 of 1 Nov 2026: Rs. 1,000.00\n\nTotal overdue: Rs. 1,000.00',
  invoice_count: 1,
  total_amount: 1000,
  hold_placed: false,
  created_at: '2026-12-04T09:00:00Z',
  lines: [],
  ...overrides,
});

describe('dunning letters (V47)', () => {
  it('prints one page per letter with the recorded subject, body and address', () => {
    const html = lettersHtml(
      [letter(), letter({ id: 'l2', customer: 'Serendib Foods' })],
      { name: 'DexLanka Plastics', currency: 'LKR' },
      'DR-2026-0001',
    );
    expect(html.match(/<section class="letter">/g)).toHaveLength(2);
    expect(html).toContain('<h1>DexLanka Plastics</h1>');
    expect(html).toContain('<p>12 Lake Road</p><p>Kandy</p>');
    expect(html).toContain('<p class="subject">Second notice: payment overdue</p>');
    expect(html).toContain('4 Dec 2026');
    expect(html).toContain('Serendib Foods');
  });

  it('escapes every value, so customer data and level texts cannot inject markup', () => {
    const html = lettersHtml(
      [
        letter({
          customer: 'Acme <script>alert(1)</script> & Sons',
          billing_address: '<img src=x onerror=alert(2)>',
          subject: 'Pay "now" <b>please</b>',
          body: "Dear Acme,\n<iframe src='x'></iframe>",
          level_name: '<i>Final</i>',
          run_number: 'DR-<1>',
        }),
      ],
      { name: 'Dex <b>Plastics</b>', currency: 'LKR' },
      '<title>',
    );
    expect(html).not.toMatch(/<script|<img|<iframe|<b>|<i>/);
    expect(html).toContain('Acme &lt;script&gt;alert(1)&lt;/script&gt; &amp; Sons');
    expect(html).toContain('&lt;img src=x onerror=alert(2)&gt;');
    expect(html).toContain('Pay &quot;now&quot; &lt;b&gt;please&lt;/b&gt;');
    expect(html).toContain('&lt;iframe src=&#39;x&#39;&gt;&lt;/iframe&gt;');
    expect(html).toContain('<h1>Dex &lt;b&gt;Plastics&lt;/b&gt;</h1>');
    expect(html).toContain('<title>&lt;title&gt;</title>');
  });

  it('builds a mailto draft with an encoded subject and CRLF body, and plain text to copy', () => {
    const href = mailtoHref(letter({ subject: 'A & B?', body: 'Line 1\nLine 2' }));
    expect(href).toBe(
      'mailto:accounts@lankafresh.example?subject=A%20%26%20B%3F&body=Line%201%0D%0ALine%202',
    );
    expect(mailtoHref(letter({ email: null }))).toMatch(/^mailto:\?subject=/);
    expect(mailtoHref(letter({ email: 'x@y.test?cc=evil@z.test' }))).toBe(
      'mailto:x@y.test%3Fcc%3Devil@z.test?subject=Second%20notice%3A%20payment%20overdue&body=' +
        encodeURIComponent(letter().body.replace(/\n/g, '\r\n')),
    );
    expect(letterText(letter({ subject: 'S', body: 'B' }))).toBe('S\n\nB');
  });
});
