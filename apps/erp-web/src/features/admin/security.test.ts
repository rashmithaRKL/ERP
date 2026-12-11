import { describe, expect, it } from 'vitest';
import { changeLines, fieldLabel, shortRequestId, signInEvent } from './security';

describe('audit before/after values', () => {
  it('lists one line per changed field with readable labels and values', () => {
    expect(
      changeLines({
        before: { credit_limit: 50000, active: true, approver_roles: ['PLANNER'] },
        after: { credit_limit: 75000, active: false, approver_roles: ['PLANNER', 'FINANCE'] },
      }),
    ).toEqual([
      'Credit limit: 50000 → 75000',
      'Active: Yes → No',
      'Approver roles: PLANNER → PLANNER, FINANCE',
    ]);
  });

  it('shows only the new values of a created record and a dash for empty values', () => {
    expect(changeLines({ before: null, after: { name: 'Acme', tax_id: '' } })).toEqual([
      'Name: Acme',
      'Tax ID: —',
    ]);
    expect(
      changeLines({
        before: { closed: true, reopen_reason: null },
        after: { closed: false, reopen_reason: 'Late bill' },
      }),
    ).toEqual(['Closed: Yes → No', 'Reopen reason: — → Late bill']);
  });

  it('ignores rows recorded before the trail kept values', () => {
    expect(changeLines(null)).toEqual([]);
    expect(changeLines(undefined)).toEqual([]);
    expect(changeLines('not an object')).toEqual([]);
  });

  it('labels unknown fields from their column name', () => {
    expect(fieldLabel('payment_days')).toBe('Payment terms (days)');
    expect(fieldLabel('shipping_method')).toBe('Shipping method');
  });
});

describe('sign-in activity', () => {
  it('labels known results and falls back to a readable code', () => {
    expect(signInEvent('ACCOUNT_LOCKED')).toMatchObject({ label: 'Account locked', tone: 'red' });
    expect(signInEvent('SIGN_IN_SUCCEEDED')).toMatchObject({ label: 'Signed in', tone: 'green' });
    expect(signInEvent('SOMETHING_NEW')).toMatchObject({ label: 'something new', tone: 'gray' });
  });

  it('shortens a request id to the prefix searched for in the server log', () => {
    expect(shortRequestId('51ab013e-3569-4438-960c-7530e1bdb36b')).toBe('51ab013e');
    expect(shortRequestId(null)).toBe('');
  });
});
