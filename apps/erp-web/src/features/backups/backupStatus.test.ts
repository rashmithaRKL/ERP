import { describe, expect, it } from 'vitest';
import { ago, backupAttention, formatBytes, formatDuration } from './backupStatus';
import type { BackupSummary } from './backupStatus';

const NOW = new Date('2026-12-03T06:00:00Z');

function summary(overrides: Partial<BackupSummary> = {}): BackupSummary {
  return {
    configured: true,
    demo: false,
    last_success_at: '2026-12-02T20:00:42Z',
    last_attempt_at: '2026-12-02T20:00:42Z',
    last_result: 'SUCCESS',
    last_message: null,
    last_drill_at: '2026-11-20T04:45:00Z',
    last_drill_result: 'PASSED',
    last_passed_drill_at: '2026-11-20T04:45:00Z',
    next_backup_at: '2026-12-03T20:00:00Z',
    backup_overdue: false,
    drill_overdue: false,
    last_failed: false,
    max_age_hours: 48,
    drill_max_age_days: 90,
    ...overrides,
  };
}

describe('backup status formatting', () => {
  it('formats sizes in binary units', () => {
    expect(formatBytes(0)).toBe('0 B');
    expect(formatBytes(1023)).toBe('1,023 B');
    expect(formatBytes(1_034_298)).toBe('1,010.1 KB');
    expect(formatBytes(3_870_000)).toBe('3.7 MB');
    expect(formatBytes(5 * 1024 ** 3)).toBe('5 GB');
    expect(formatBytes(null)).toBe('—');
    expect(formatBytes(-1)).toBe('—');
  });

  it('formats durations for RPO, RTO and run times', () => {
    expect(formatDuration(15.2)).toBe('15.2 s');
    expect(formatDuration(28)).toBe('28 s');
    expect(formatDuration(245)).toBe('4 min 5 s');
    expect(formatDuration(120)).toBe('2 min');
    expect(formatDuration(31_500)).toBe('8 h 45 min');
    expect(formatDuration(86_400 * 3 + 3600 * 4)).toBe('3 d 4 h');
    expect(formatDuration(undefined)).toBe('—');
  });

  it('says how long ago something happened', () => {
    expect(ago('2026-12-03T05:59:30Z', NOW)).toBe('just now');
    expect(ago('2026-12-03T05:30:00Z', NOW)).toBe('30 min ago');
    expect(ago('2026-12-02T20:00:42Z', NOW)).toBe('10 h ago');
    expect(ago('2026-11-20T04:45:00Z', NOW)).toBe('13 days ago');
    expect(ago(null, NOW)).toBe('never');
    expect(ago('2026-12-04T00:00:00Z', NOW)).toContain('future');
  });
});

describe('backup attention texts', () => {
  it('has nothing to say when backups and drills are recent', () => {
    expect(backupAttention(summary(), NOW)).toEqual({ missing: null, failed: null, drill: null });
    expect(backupAttention(undefined, NOW)).toEqual({ missing: null, failed: null, drill: null });
  });

  it('reports an overdue backup with the last success and the failed attempt', () => {
    const a = backupAttention(
      summary({
        backup_overdue: true,
        last_success_at: '2026-11-30T20:00:00Z',
        last_failed: true,
        last_attempt_at: '2026-12-02T20:00:31Z',
        last_message: 'pg_dump: connection refused',
      }),
      NOW,
    );
    expect(a.missing?.title).toBe('No successful backup in the last 48 hours');
    expect(a.missing?.body).toContain('2 days ago');
    expect(a.missing?.body).toContain('pg_dump: connection refused');
    expect(a.failed).toBeNull(); // the overdue item already says it
  });

  it('distinguishes "never backed up" from "not set up"', () => {
    expect(
      backupAttention(summary({ backup_overdue: true, last_success_at: null }), NOW).missing?.body,
    ).toContain('No successful backup has been recorded yet');
    expect(
      backupAttention(summary({ backup_overdue: true, last_success_at: null, configured: false }), NOW)
        .missing?.body,
    ).toContain('not set up');
  });

  it('reports a failed latest attempt while the last success is still recent', () => {
    const a = backupAttention(
      summary({ last_failed: true, last_message: 'disk full', last_attempt_at: '2026-12-03T05:00:00Z' }),
      NOW,
    );
    expect(a.missing).toBeNull();
    expect(a.failed?.title).toBe('The last backup attempt failed');
    expect(a.failed?.body).toContain('disk full');
  });

  it('reports an old or missing restore drill', () => {
    expect(backupAttention(summary({ drill_overdue: true }), NOW).drill?.title).toBe(
      'Restore drill older than 90 days',
    );
    expect(
      backupAttention(summary({ drill_overdue: true, last_passed_drill_at: null }), NOW).drill?.title,
    ).toBe('No restore drill recorded');
  });
});
