import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { Receipt } from './api';
import {
  accountLabel,
  ageWarning,
  badgeCount,
  daysProblem,
  noteProblem,
  referenceExample,
  referenceFormatProblem,
  reviewRule,
  tenderVerificationNote,
  toleranceProblem,
} from './bankTransfer';
import type {
  BankTransfer,
  Candidates,
  TransferDetail,
  TransferMethod,
  TransferSetting,
} from './bankTransfer';
import { bankSettingProblem, BankSettingsList } from './BankPaymentSettings';
import { TransferList, TransferReview } from './BankTransferQueue';
import { BankTransferTender, TransferBadge } from './BankTransferTender';
import { receiptHtml } from './receipt';

const NOW = Date.parse('2026-12-23T12:00:00Z');
const hoursAgo = (hours: number) => new Date(NOW - hours * 3_600_000).toISOString();
const noop = () => undefined;

const transfer = (over: Partial<TransferDetail> = {}): TransferDetail => ({
  id: 'bt-1',
  number: 'FC-000108-T1',
  status: 'PENDING',
  overdue: false,
  amount: '2450.00',
  reference: 'FC-261223-004',
  business_date: '2026-12-23',
  expires_on: '2026-12-30',
  created_at: hoursAgo(2),
  sale_id: 'sale-1',
  sale_number: 'FC-000108',
  register_name: 'Front counter',
  method_id: 'm-bank',
  method_name: 'Bank transfer',
  cashier_id: 'u-cashier',
  cashier_name: 'Nimali Perera',
  bank_name: 'Commercial Bank',
  account_last4: '6789',
  may_decide: true,
  ...over,
});

const candidates = (over: Partial<Candidates> = {}): Candidates => ({
  window: { from: '2026-12-20', to: '2026-12-26' },
  tolerance: '5.00',
  items: [
    {
      id: 'sl-1',
      txn_date: '2026-12-23',
      description: 'CEFT FC-261223-004',
      reference: 'FC-261223-004',
      amount: '2450.00',
      difference: '0.00',
      days: 0,
      reference_matched: true,
      score: 100,
    },
    {
      id: 'sl-2',
      txn_date: '2026-12-24',
      description: 'Transfer',
      reference: 'CAKE',
      amount: '2447.00',
      difference: '-3.00',
      days: 1,
      reference_matched: false,
      score: 55,
    },
  ],
  ...over,
});

const method: TransferMethod = {
  method_id: 'm-bank',
  code: 'BANK',
  name: 'Bank transfer',
  bank_account_id: 'ba-1',
  bank_name: 'Commercial Bank',
  account_last4: '6789',
  reference_format: '{REGISTER}-{DATE}-{SEQ}',
  reference_hint: 'Quote the reference in the description',
  suggested_reference: 'FC-261223-004',
};

describe('bank-transfer checkout (V118)', () => {
  it('shows the bank, last four digits, hint and suggested reference, and says the payment stays pending', () => {
    const html = renderToStaticMarkup(
      <BankTransferTender amount={245000n} method={method} onUseSuggestion={noop} />,
    );
    expect(html).toContain('Rs. 2,450.00');
    expect(html).toContain('Commercial Bank ····6789');
    expect(html).toContain('Quote the reference in the description');
    expect(html).toContain('FC-261223-004');
    expect(html).toContain('Use this reference');
    expect(html).toContain('pending verification');
    expect(html).toContain('aria-label="Copy reference"');
  });

  it('leaves out the suggestion when the format has none', () => {
    const html = renderToStaticMarkup(
      <BankTransferTender
        amount={100n}
        method={{ ...method, suggested_reference: null, reference_hint: '' }}
      />,
    );
    expect(html).not.toContain('Reference to quote');
    expect(html).not.toContain('Instructions');
  });

  it('labels the receipt tender while the transfer is pending', () => {
    const receipt: Receipt = {
      copy: false,
      sale: { number: 'FC-000108', total_amount: 2450, change_amount: 0, subtotal: 2450, tax_amount: 0 },
      lines: [],
      tenders: [
        {
          name: 'Bank transfer',
          type: 'BANK',
          amount: 2450,
          reference: 'FC-261223-004',
          transfer_status: 'PENDING',
        },
      ],
      tax: [],
      returns: [],
    };
    expect(receiptHtml(receipt)).toContain('FC-261223-004 Transfer pending verification');
    expect(tenderVerificationNote({ transfer_status: 'VERIFIED' })).toBe('Transfer verified');
    expect(tenderVerificationNote({ transfer_status: 'EXPIRED' })).toBe('Transfer not received');
    expect(tenderVerificationNote({ type: 'CASH' })).toBe('');
    expect(renderToStaticMarkup(<TransferBadge value="PENDING" />)).toContain('badge amber');
    expect(renderToStaticMarkup(<TransferBadge value="EXPIRED" />)).toContain('badge red');
    expect(accountLabel('Commercial Bank', '6789')).toBe('Commercial Bank ····6789');
  });
});

describe('bank-transfer verification queue (V118)', () => {
  it('warns after a day and marks overdue from the server flag, only while pending', () => {
    expect(ageWarning(transfer({ created_at: hoursAgo(2) }), NOW)).toEqual({ level: 'none', label: '2 h' });
    expect(ageWarning(transfer({ created_at: hoursAgo(30) }), NOW).level).toBe('warn');
    expect(ageWarning(transfer({ created_at: hoursAgo(200), overdue: true }), NOW)).toEqual({
      level: 'overdue',
      label: '8 days',
    });
    expect(ageWarning(transfer({ created_at: hoursAgo(200), status: 'VERIFIED' }), NOW).level).toBe('none');
  });

  it('blocks the cashier who took the payment, other roles and decided transfers', () => {
    expect(reviewRule(transfer(), 'u-finance', true)).toEqual({ allowed: true });
    expect(reviewRule(transfer(), 'u-cashier', true)).toMatchObject({ allowed: false, reason: 'self' });
    expect(reviewRule(transfer(), 'u-sales', false)).toMatchObject({ allowed: false, reason: 'role' });
    expect(reviewRule(transfer({ may_decide: false }), 'u-finance', true)).toMatchObject({ reason: 'role' });
    expect(reviewRule(transfer({ status: 'REJECTED' }), 'u-finance', true)).toMatchObject({
      reason: 'status',
      message: 'This transfer is rejected.',
    });
  });

  it('lists transfers with age warnings and the reader’s own tenders', () => {
    const items: BankTransfer[] = [
      transfer({ id: 'a', overdue: true, created_at: hoursAgo(200) }),
      transfer({ id: 'b', number: 'FC-000109-T1', cashier_id: 'u-me' }),
    ];
    const html = renderToStaticMarkup(
      <TransferList items={items} userId="u-me" filter="PENDING" now={NOW} onOpen={noop} />,
    );
    expect(html).toContain('overdue · 8 days');
    expect(html).toContain('age-overdue');
    expect(html).toContain('Nimali Perera (you)');
    expect(html).toContain('Commercial Bank ····6789');
    expect(html).toContain('expires 2026-12-30');
    expect(html).toContain('aria-label="Open transfer FC-000109-T1"');
  });

  it('has an empty state per filter', () => {
    const pending = renderToStaticMarkup(
      <TransferList items={[]} userId="u" filter="PENDING" onOpen={noop} />,
    );
    expect(pending).toContain('No transfers waiting');
    const all = renderToStaticMarkup(<TransferList items={[]} userId="u" filter="ALL" onOpen={noop} />);
    expect(all).toContain('No transfers found');
  });

  const review = (over: Partial<Parameters<typeof TransferReview>[0]>) =>
    renderToStaticMarkup(
      <TransferReview
        transfer={transfer()}
        userId="u-finance"
        decider
        candidates={candidates()}
        candidatesLoading={false}
        candidatesError=""
        pending={false}
        error=""
        now={NOW}
        onVerify={noop}
        onReject={noop}
        onClose={noop}
        {...over}
      />,
    );

  it('offers the best candidate first, with verify and reject, to another finance user', () => {
    const html = review({});
    expect(html).toContain('Matching bank credits');
    expect(html).toContain('Unmatched credits from 2026-12-20 to 2026-12-26');
    expect(html).toContain('reference matches · exact amount');
    expect(html).toContain('reference differs · difference');
    expect(html).toContain('checked="" value="sl-1"');
    expect(html).toContain('Note (optional)');
    expect(html).toContain('Verify against this credit');
    expect(html).toContain('Reject…');
  });

  it('asks for a note when the best credit’s reference differs', () => {
    const only = candidates();
    const html = review({ candidates: { ...only, items: [only.items[1]] } });
    expect(html).toContain('Note (required: the reference differs)');
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*title="Give the note in at least 3 characters\."/);
  });

  it('shows the self-verification block instead of the actions', () => {
    const html = review({ userId: 'u-cashier' });
    expect(html).toContain(
      'You took this payment at the till, so a different finance user must verify or reject it.',
    );
    expect(html).toContain('pos-bank-block');
    expect(html).not.toContain('Verify against this credit');
    expect(html).not.toContain('Matching bank credits');
  });

  it('shows a sales manager the transfer without decisions', () => {
    const html = review({ userId: 'u-sales', decider: false });
    expect(html).toContain('Finance verifies bank transfers');
    expect(html).not.toContain('Reject…');
  });

  it('says when no credit matches yet, and when credits fail to load', () => {
    expect(review({ candidates: candidates({ items: [] }) })).toContain('No imported credit matches yet');
    expect(review({ candidates: undefined, candidatesError: 'Network down' })).toContain(
      'Bank credits could not be loaded: Network down',
    );
    expect(review({ candidates: undefined, candidatesLoading: true })).toContain('Looking for bank credits');
  });

  it('shows a decided transfer’s bank credit and journal', () => {
    const html = review({
      transfer: transfer({
        status: 'VERIFIED',
        decided_by_name: 'Sanjaya Finance',
        decided_on: '2026-12-24',
        statement_line: {
          id: 'sl-1',
          txn_date: '2026-12-23',
          description: 'CEFT',
          reference: 'FC-261223-004',
          amount: '2450.00',
        },
        entry_reference: 'POS-TRF-FC-000108-T1',
      }),
    });
    expect(html).toContain('Sanjaya Finance · 2026-12-24');
    expect(html).toContain('POS-TRF-FC-000108-T1');
    expect(html).not.toContain('Verify against this credit');
  });

  it('warns on an old transfer inside the review', () => {
    expect(review({ transfer: transfer({ created_at: hoursAgo(30) }) })).toContain('Waiting 30 h.');
    expect(review({ transfer: transfer({ created_at: hoursAgo(200), overdue: true }) })).toContain(
      'It passed its expiry date (2026-12-30).',
    );
  });

  it('needs 3 to 400 characters for reasons and notes', () => {
    expect(noteProblem(' no')).toBe('Give the reason in at least 3 characters.');
    expect(noteProblem('No credit after 7 days')).toBe('');
    expect(noteProblem('x'.repeat(401), 'note')).toBe('Keep the note to 400 characters.');
  });

  it('counts what awaits a finance reviewer, else every pending transfer', () => {
    const state = {
      pending: 5,
      pending_amount: 0,
      overdue: 1,
      awaiting_my_review: 3,
      oldest_business_date: null,
    };
    expect(badgeCount(state, true)).toBe(3);
    expect(badgeCount(state, false)).toBe(5);
    expect(badgeCount(undefined, true)).toBe(0);
  });
});

describe('bank transfer settings (V118)', () => {
  const setting = (over: Partial<TransferSetting> = {}): TransferSetting => ({
    method_id: 'm-bank',
    code: 'BANK',
    name: 'Bank transfer',
    active: true,
    enabled: true,
    bank_account_id: 'ba-1',
    bank_name: 'Commercial Bank',
    account_last4: '6789',
    reference_format: 'CRB-{SEQ}',
    reference_hint: '',
    amount_tolerance: '5.00',
    match_window_days: 3,
    expiry_days: 7,
    loss_account: 'CASH_OVER_SHORT',
    pending: 2,
    ...over,
  });

  it('checks the reference format as the server does', () => {
    expect(referenceFormatProblem('')).toBe('');
    expect(referenceFormatProblem('{REGISTER}-{DATE}')).toContain('Include {SEQ}');
    expect(referenceFormatProblem('{SHOP}-{SEQ}')).toContain('Use capital letters');
    expect(referenceFormatProblem('crb-{SEQ}')).toContain('Use capital letters');
    expect(referenceFormatProblem('{REGISTER}-{DATE}-{SEQ}')).toBe('');
    expect(referenceExample('{REGISTER}-{DATE}-{SEQ}')).toBe('FC-261223-004');
    expect(referenceExample('')).toBe('no suggestion');
  });

  it('checks the tolerance and day ranges', () => {
    expect(toleranceProblem('5.00')).toBe('');
    expect(toleranceProblem('-1')).toContain('Enter the tolerance');
    expect(toleranceProblem('1000.01')).toBe('The tolerance cannot be more than Rs. 1,000.00.');
    expect(daysProblem('The expiry', '0', 1, 90)).toBe('The expiry is a whole number of days from 1 to 90.');
    expect(daysProblem('The match window', '0', 0, 31)).toBe('');
  });

  it('needs an account before verification is on', () => {
    const values = {
      enabled: true,
      account: '',
      format: '{SEQ}',
      hint: '',
      tolerance: '0',
      window: '3',
      expiry: '7',
      loss: 'CASH_OVER_SHORT',
    };
    expect(bankSettingProblem(values)).toBe('Choose the bank account before turning verification on.');
    expect(bankSettingProblem({ ...values, enabled: false })).toBe('');
    expect(bankSettingProblem({ ...values, account: 'ba-1', expiry: '91' })).toContain('The expiry');
  });

  it('lists each bank method with its account, example reference, tolerance and windows', () => {
    const html = renderToStaticMarkup(<BankSettingsList items={[setting()]} canEdit onEdit={noop} />);
    expect(html).toContain('verification on');
    expect(html).toContain('2 pending');
    expect(html).toContain('Commercial Bank ····6789');
    expect(html).toContain('e.g. CRB-004');
    expect(html).toContain('Rs. 5.00');
    expect(html).toContain('± 3 days · expires after 7 days · loss to CASH_OVER_SHORT');
    expect(html).toContain('Edit bank transfer settings for Bank transfer');
  });

  it('hides Edit from readers and explains an empty list', () => {
    const html = renderToStaticMarkup(
      <BankSettingsList
        items={[setting({ enabled: false, bank_account_id: null, pending: 0 })]}
        canEdit={false}
        onEdit={noop}
      />,
    );
    expect(html).toContain('verification off');
    expect(html).toContain('Not set');
    expect(html).not.toContain('Edit bank transfer settings');
    expect(renderToStaticMarkup(<BankSettingsList items={[]} canEdit onEdit={noop} />)).toContain(
      'No bank transfer or QR payment method yet',
    );
  });
});
