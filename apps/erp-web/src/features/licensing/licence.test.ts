import { describe, expect, it } from 'vitest';
import type { LicenceSummary } from '../../lib/api';
import {
  atUserLimit,
  checkLicenceFile,
  daysText,
  licenceBanner,
  stateLabel,
  stateTone,
  usageLabel,
} from './licence';

const base: LicenceSummary = {
  state: 'VALID',
  readOnly: false,
  enforced: true,
  endsAt: '2027-01-01T00:00:00Z',
  graceEndsAt: '2027-01-15T00:00:00Z',
  daysLeft: 200,
  graceDaysLeft: 0,
  evaluationEndsAt: null,
  evaluationDaysLeft: 0,
  expiringSoon: false,
  revoked: false,
  message: 'Licensed until 1 Jan 2027.',
  clockWarning: false,
};
const summary = (patch: Partial<LicenceSummary>): LicenceSummary => ({ ...base, ...patch });

describe('licence banner', () => {
  it('shows nothing for a valid licence far from expiry', () => {
    expect(licenceBanner(base, 'ADMIN')).toBeNull();
    expect(licenceBanner(base, 'PLANNER')).toBeNull();
    expect(licenceBanner(undefined, 'ADMIN')).toBeNull();
  });

  it('warns administrators only from 30 days before expiry', () => {
    const soon = summary({ expiringSoon: true, daysLeft: 12 });
    expect(licenceBanner(soon, 'ADMIN')).toMatchObject({
      tone: 'amber',
      title: 'Licence expires soon',
      manage: true,
    });
    expect(licenceBanner(soon, 'OPERATOR')).toBeNull();
  });

  it('shows the grace period and read-only mode to everyone, with the manage link for administrators', () => {
    const grace = summary({ state: 'GRACE', message: 'Your licence expired…' });
    expect(licenceBanner(grace, 'VIEWER')).toMatchObject({ tone: 'amber', manage: false });
    expect(licenceBanner(summary({ state: 'GRACE', revoked: true }), 'ADMIN')?.title).toContain('revoked');
    const readOnly = summary({
      state: 'EXPIRED',
      readOnly: true,
      message: 'Read-only: … Your data is safe …',
    });
    expect(licenceBanner(readOnly, 'VIEWER')).toMatchObject({
      tone: 'red',
      title: 'Read-only workspace',
      manage: false,
      message: 'Read-only: … Your data is safe …',
    });
    expect(licenceBanner(readOnly, 'ADMIN')?.manage).toBe(true);
  });

  it('tells administrators about evaluation, a clock set back and unenforced expiry', () => {
    expect(licenceBanner(summary({ state: 'EVALUATION' }), 'ADMIN')?.tone).toBe('blue');
    expect(licenceBanner(summary({ state: 'EVALUATION' }), 'PLANNER')).toBeNull();
    expect(licenceBanner(summary({ clockWarning: true }), 'ADMIN')?.title).toContain('clock');
    expect(licenceBanner(summary({ state: 'EXPIRED', enforced: false }), 'ADMIN')?.title).toBe(
      'Expired (not enforced)',
    );
    expect(licenceBanner(summary({ state: 'DEMO', enforced: false }), 'ADMIN')).toBeNull();
  });
});

describe('licence labels', () => {
  it('names states and tones', () => {
    expect(stateLabel('MISSING')).toBe('No licence');
    expect(stateLabel('nope')).toBe('Unknown');
    expect(stateTone('VALID')).toBe('green');
    expect(stateTone('GRACE')).toBe('amber');
    expect(stateTone('INVALID')).toBe('red');
    expect(stateTone('EVALUATION')).toBe('blue');
    expect(stateTone('DEMO')).toBe('gray');
  });

  it('shows user usage and the limit', () => {
    expect(usageLabel(7, 10)).toBe('7 of 10 users');
    expect(usageLabel(1, null)).toBe('1 active user');
    expect(atUserLimit(10, 10, true)).toBe(true);
    expect(atUserLimit(12, 10, true)).toBe(true);
    expect(atUserLimit(9, 10, true)).toBe(false);
    expect(atUserLimit(10, 10, false)).toBe(false);
    expect(daysText(0)).toBe('less than a day');
    expect(daysText(1)).toBe('1 day');
    expect(daysText(12)).toBe('12 days');
  });

  it('pre-checks the chosen file', () => {
    expect(checkLicenceFile('licence.json', 2000)).toBeNull();
    expect(checkLicenceFile('photo.png', 2000)).toContain('.json');
    expect(checkLicenceFile('big.json', 70_000)).toContain('64 KB');
    expect(checkLicenceFile('empty.json', 0)).toContain('empty');
  });
});
