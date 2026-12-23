import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { Receipt } from './api';
import {
  ageWarning,
  needsVerification,
  payeeAccount,
  pendingCount,
  rankCredits,
  referenceFormatProblem,
  rejectReasonProblem,
  reviewRule,
  tenderVerificationNote,
  toleranceProblem,
  transferReference,
} from './bankTransfer';
import type { BankCredit, BankSetting, BankTransfer } from './bankTransfer';
import { bankSettingProblem, BankSettingsList } from './BankPaymentSettings';
import { TransferList, TransferReview } from './BankTransferQueue';
import { BankTransferTender, TransferBadge } from './BankTransferTender';
import { receiptHtml } from './receipt';

const NOW = Date.parse('2026-12-23T12:00:00Z');
const hoursAgo = (hours: number) => new Date(NOW - hours * 3_600_000).toISOString();

const transfer = (over: Partial<BankTransfer> = {}): BankTransfer => ({
  id: 'bt-1',
  status: 'PENDING',
  amount: '2450.00',
  reference: 'FC1-261223-K7Q2MX',
  method_id: 'm-bank',
  method_name: 'Bank transfer',
  register_name: 'Front counter',
  session_id: 's-1',
  receipt_number: 'FC-000108',
  requested_by: 'u-cashier',
  requested_by_name: 'Nimali Perera',
  created_at: hoursAgo(2),
  ...over,
});

const credit = (over: Partial<BankCredit> = {}): BankCredit => ({
  statement_line_id: 'sl-1',
  date: '2026-12-23',
  amount: '2450.00',
  reference: 'FC1-261223-K7Q2MX',
  bank_account_name: 'Commercial Bank current',
  ...over,
});

const noop = () => undefined;

describe('bank-transfer checkout (V118)', () => {
  it('needs verification only on bank methods marked so', () => {
    expect(needsVerification({ id: 'm', type: 'BANK', bank_verification_required: true })).toBe(true);
    expect(needsVerification({ id: 'm', type: 'BANK', bank_verification_required: false })).toBe(false);
    expect(needsVerification({ id: 'm', type: 'CARD', bank_verification_required: true })).toBe(false);
  });

  it('builds the reference from the format, register and business date', () => {
    const parts = { register: 'fc-1', date: '2026-12-23', code: 'k7q2mx' };
    expect(transferReference('{REGISTER}-{DATE}-{CODE}', parts)).toBe('FC1-261223-K7Q2MX');
    expect(transferReference('CRB/{CODE}', parts)).toBe('CRB/K7Q2MX');
    // An unusable format falls back to the default, so every payment still gets its own code.
    expect(transferReference('{NAME}', parts)).toBe('FC1-261223-K7Q2MX');
    expect(transferReference('{CODE}', { ...parts, register: '' })).toBe('K7Q2MX');
  });

  it('shows the shop’s account and the reference, and says the payment stays pending', () => {
    const html = renderToStaticMarkup(
      <BankTransferTender
        amount={245000n}
        account={payeeAccount({
          id: 'm',
          account_holder: 'CakeRBakers (Pvt) Ltd',
          bank_name: 'Commercial Bank',
          account_number: '1000 2345 6789',
        })}
        reference="FC1-261223-K7Q2MX"
      />,
    );
    expect(html).toContain('Rs. 2,450.00');
    expect(html).toContain('CakeRBakers (Pvt) Ltd');
    expect(html).toContain('1000 2345 6789');
    expect(html).toContain('FC1-261223-K7Q2MX');
    expect(html).toContain('pending verification');
    expect(html).toContain('aria-label="Copy reference"');
  });

  it('warns when the method has no account', () => {
    const html = renderToStaticMarkup(
      <BankTransferTender amount={100n} account={{ holder: '', bank: '', number: '' }} reference="X" />,
    );
    expect(html).toContain('role="alert"');
    expect(html).toContain('No bank account is set');
  });

  it('marks the receipt tender pending verification', () => {
    const receipt: Receipt = {
      copy: false,
      sale: { number: 'FC-000108', total_amount: 2450, change_amount: 0, subtotal: 2450, tax_amount: 0 },
      lines: [],
      tenders: [
        {
          name: 'Bank transfer',
          type: 'BANK',
          amount: 2450,
          reference: 'FC1-261223-K7Q2MX',
          verification_status: 'PENDING',
        },
      ],
      tax: [],
      returns: [],
    };
    expect(receiptHtml(receipt)).toContain('FC1-261223-K7Q2MX PENDING VERIFICATION');
    expect(tenderVerificationNote({ verification_status: 'VERIFIED' })).toBe('verified');
    expect(tenderVerificationNote({ type: 'CASH' })).toBe('');
    expect(renderToStaticMarkup(<TransferBadge value="PENDING" />)).toContain('badge amber');
    expect(renderToStaticMarkup(<TransferBadge value="REJECTED" />)).toContain('badge red');
  });
});

describe('bank-transfer verification queue (V118)', () => {
  it('warns after a day and marks overdue after three, only while pending', () => {
    expect(ageWarning(transfer({ created_at: hoursAgo(2) }), NOW)).toEqual({ level: 'none', label: '2 h' });
    expect(ageWarning(transfer({ created_at: hoursAgo(30) }), NOW).level).toBe('warn');
    expect(ageWarning(transfer({ created_at: hoursAgo(80) }), NOW)).toEqual({
      level: 'overdue',
      label: '3 days',
    });
    expect(ageWarning(transfer({ created_at: hoursAgo(80), status: 'VERIFIED' }), NOW).level).toBe('none');
  });

  it('blocks the cashier who took the payment, other roles and decided transfers', () => {
    expect(reviewRule(transfer(), 'u-finance', true)).toEqual({ allowed: true });
    expect(reviewRule(transfer(), 'u-cashier', true)).toMatchObject({ allowed: false, reason: 'self' });
    expect(reviewRule(transfer(), 'u-other', false)).toMatchObject({ allowed: false, reason: 'role' });
    expect(reviewRule(transfer({ can_review: false }), 'u-other', true)).toMatchObject({ reason: 'role' });
    expect(reviewRule(transfer({ status: 'REJECTED' }), 'u-finance', true)).toMatchObject({
      reason: 'status',
    });
  });

  it('ranks credits by reference and exact amount and drops those outside the tolerance', () => {
    const credits = [
      credit({ statement_line_id: 'near', amount: '2445.00', reference: 'FC1-261223-K7Q2MX' }),
      credit({ statement_line_id: 'other', amount: '2450.00', reference: 'SALARY' }),
      credit({ statement_line_id: 'best', amount: '2450.00', reference: 'fc1 261223 k7q2mx' }),
      credit({ statement_line_id: 'far', amount: '2300.00' }),
    ];
    expect(rankCredits(transfer(), credits, '5.00').map((m) => m.credit.statement_line_id)).toEqual([
      'best',
      'near',
      'other',
    ]);
    expect(rankCredits(transfer(), credits, 0).map((m) => m.credit.statement_line_id)).toEqual([
      'best',
      'other',
    ]);
  });

  it('lists transfers with age warnings and the reviewer’s own payments', () => {
    const html = renderToStaticMarkup(
      <TransferList
        items={[transfer({ id: 'a', created_at: hoursAgo(80) }), transfer({ id: 'b', requested_by: 'u-me' })]}
        userId="u-me"
        status="PENDING"
        now={NOW}
        onOpen={noop}
      />,
    );
    expect(html).toContain('overdue · 3 days');
    expect(html).toContain('age-overdue');
    expect(html).toContain('Nimali Perera (you)');
    expect(html).toContain('aria-label="Review transfer FC1-261223-K7Q2MX"');
  });

  it('has an empty state per filter', () => {
    const pending = renderToStaticMarkup(
      <TransferList items={[]} userId="u" status="PENDING" onOpen={noop} />,
    );
    expect(pending).toContain('No transfers waiting');
    const all = renderToStaticMarkup(<TransferList items={[]} userId="u" status="ALL" onOpen={noop} />);
    expect(all).toContain('No transfers found');
  });

  const review = (over: Partial<Parameters<typeof TransferReview>[0]>) =>
    renderToStaticMarkup(
      <TransferReview
        transfer={transfer()}
        userId="u-finance"
        reviewer
        credits={[credit()]}
        creditsLoading={false}
        creditsError=""
        tolerance="0"
        pending={false}
        error=""
        now={NOW}
        onVerify={noop}
        onReject={noop}
        onClose={noop}
        {...over}
      />,
    );

  it('offers the suggested credit, verify and reject to another reviewer', () => {
    const html = review({});
    expect(html).toContain('Matching bank credits');
    expect(html).toContain('reference matches · exact amount');
    expect(html).toContain('checked=""');
    expect(html).toContain('Verify against this credit');
    expect(html).toContain('Reject…');
  });

  it('shows the self-verification block instead of the actions', () => {
    const html = review({ userId: 'u-cashier' });
    expect(html).toContain('You took this payment, so another finance user or manager must verify it.');
    expect(html).not.toContain('Verify against this credit');
    expect(html).not.toContain('Matching bank credits');
  });

  it('says when no imported credit matches yet, and when credits fail to load', () => {
    expect(review({ credits: [] })).toContain('No imported credit matches');
    expect(review({ credits: [], creditsError: 'Network down' })).toContain(
      'Bank credits could not be loaded: Network down',
    );
    expect(review({ credits: [], creditsLoading: true })).toContain('Looking for bank credits');
  });

  it('warns on an old transfer inside the review', () => {
    expect(review({ transfer: transfer({ created_at: hoursAgo(30) }) })).toContain('Waiting 30 h.');
  });

  it('needs a 3 to 200 character rejection reason', () => {
    expect(rejectReasonProblem(' no')).toBe('Give the reason in at least 3 characters.');
    expect(rejectReasonProblem('No credit after 3 days')).toBe('');
    expect(rejectReasonProblem('x'.repeat(201))).toBe('Keep the reason to 200 characters.');
  });

  it('counts pending transfers for the navigation badge', () => {
    expect(pendingCount({ items: [], counts: { pending: 4 } }, { pending_bank_transfers: 1 })).toBe(4);
    expect(pendingCount(undefined, { pending_bank_transfers: 2 })).toBe(2);
    expect(pendingCount(undefined, undefined)).toBe(0);
  });
});

describe('bank payment settings (V118)', () => {
  const setting = (over: Partial<BankSetting> = {}): BankSetting => ({
    method_id: 'm-bank',
    method_name: 'Bank transfer',
    required: true,
    bank_account_id: 'ba-1',
    bank_account_name: 'Current account',
    bank_name: 'Commercial Bank',
    account_number: '1000 2345 6789',
    reference_format: 'CRB-{CODE}',
    tolerance: '5.00',
    ...over,
  });

  it('checks the reference format and tolerance', () => {
    expect(referenceFormatProblem('')).toBe('Enter a reference format.');
    expect(referenceFormatProblem('{REGISTER}-{DATE}')).toContain('Include {CODE}');
    expect(referenceFormatProblem('{SHOP}-{CODE}')).toContain('{SHOP} is not a known part');
    expect(referenceFormatProblem('CRB {CODE}')).toBe('Use letters, digits and - / _ . only.');
    expect(referenceFormatProblem('{REGISTER}-{DATE}-{CODE}')).toBe('');
    expect(toleranceProblem('5.00')).toBe('');
    expect(toleranceProblem('-1')).toContain('Enter the tolerance');
    expect(toleranceProblem('1000.01')).toBe('The tolerance cannot be more than Rs. 1,000.00.');
  });

  it('needs an account before verification is on', () => {
    const values = { required: true, account: '', format: '{CODE}', tolerance: '0' };
    expect(bankSettingProblem(values)).toBe('Choose the bank account before turning verification on.');
    expect(bankSettingProblem({ ...values, required: false })).toBe('');
    expect(bankSettingProblem({ ...values, account: 'ba-1' })).toBe('');
  });

  it('lists each bank method with its account, reference example and tolerance', () => {
    const html = renderToStaticMarkup(<BankSettingsList items={[setting()]} canEdit onEdit={noop} />);
    expect(html).toContain('verification on');
    expect(html).toContain('Current account · Commercial Bank · 1000 2345 6789');
    expect(html).toContain('e.g. CRB-K7Q2MX');
    expect(html).toContain('Rs. 5.00');
    expect(html).toContain('Edit bank settings for Bank transfer');
  });

  it('hides Edit from readers and explains an empty list', () => {
    const html = renderToStaticMarkup(
      <BankSettingsList
        items={[setting({ required: false, bank_account_id: null })]}
        canEdit={false}
        onEdit={noop}
      />,
    );
    expect(html).toContain('verification off');
    expect(html).toContain('Not set');
    expect(html).not.toContain('Edit bank settings');
    expect(renderToStaticMarkup(<BankSettingsList items={[]} canEdit onEdit={noop} />)).toContain(
      'No bank transfer or QR payment method yet',
    );
  });
});
