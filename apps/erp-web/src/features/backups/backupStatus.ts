import type { BackupSummary } from '../../lib/api';
import { fmt } from '../../lib/format';

/** The `backups` state key (V35, ADMIN only); defined with the other state types in `lib/api.ts`. */
export type { BackupSummary };

/** One backup run of the status record (`history`, `lastBackup`, `lastSuccess`). */
export type BackupRun = {
  at?: string;
  startedAt?: string;
  result?: 'SUCCESS' | 'FAILED' | string;
  label?: string;
  file?: string;
  manifest?: string;
  sizeBytes?: number;
  durationSeconds?: number;
  schemaVersion?: string;
  appVersion?: string;
  keyId?: string;
  verification?: string;
  message?: string;
};

/** One restore drill (`lastDrill`, `lastPassedDrill`). */
export type BackupDrill = {
  at?: string;
  result?: 'PASSED' | 'FAILED' | string;
  backupFile?: string;
  backupCreatedAt?: string;
  rpoSeconds?: number;
  rtoSeconds?: number;
  report?: string;
  message?: string;
  database?: string;
};

/** `GET /api/admin/backups`. */
export type BackupsOverview = {
  demo: boolean;
  configured: boolean;
  statusFile: string | null;
  readError: string | null;
  checkedAt: string;
  health: BackupSummary;
  schedule: { dailyAt?: string; taskName?: string; registeredAt?: string } | null;
  lastBackup: BackupRun | null;
  lastSuccess: BackupRun | null;
  lastDrill: BackupDrill | null;
  lastPassedDrill: BackupDrill | null;
  retention: { keepDaily?: number; keepWeekly?: number; at?: string; kept?: number; deleted?: number } | null;
  updatedAt: string | null;
  history: BackupRun[];
};

/** Bytes in binary units with one decimal: `1,034,298` → "1.0 MB". */
export function formatBytes(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes) || bytes < 0) return '—';
  if (bytes < 1024) return `${fmt(bytes)} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let value = bytes / 1024;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit++;
  }
  return `${fmt(value, 1)} ${units[unit]}`;
}

/** A duration for RPO/RTO and run times: "15.2 s", "4 min 5 s", "2 h 10 min", "3 d 4 h". */
export function formatDuration(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined || !Number.isFinite(seconds) || seconds < 0) return '—';
  if (seconds < 60) return `${fmt(seconds, 1)} s`;
  const s = Math.round(seconds);
  if (s < 3600) return `${Math.floor(s / 60)} min${s % 60 ? ` ${s % 60} s` : ''}`;
  if (s < 86400) {
    const m = Math.floor((s % 3600) / 60);
    return `${Math.floor(s / 3600)} h${m ? ` ${m} min` : ''}`;
  }
  const h = Math.floor((s % 86400) / 3600);
  return `${Math.floor(s / 86400)} d${h ? ` ${h} h` : ''}`;
}

/** How long ago `iso` was, relative to `now`: "just now", "12 min ago", "4 h ago", "3 days ago". */
export function ago(iso: string | null | undefined, now: Date): string {
  if (!iso) return 'never';
  const then = Date.parse(iso);
  if (Number.isNaN(then)) return '—';
  const seconds = (now.getTime() - then) / 1000;
  if (seconds < 0) return 'in the future (check the clock)';
  if (seconds < 90) return 'just now';
  if (seconds < 3600) return `${Math.round(seconds / 60)} min ago`;
  if (seconds < 48 * 3600) return `${Math.round(seconds / 3600)} h ago`;
  return `${Math.round(seconds / 86400)} days ago`;
}

/** The attention texts for the backup groups (shared by the attention center and the Backups section). */
export function backupAttention(summary: BackupSummary | undefined, now: Date) {
  if (!summary) return { missing: null, failed: null, drill: null };
  const failure = summary.last_failed
    ? `The last attempt (${ago(summary.last_attempt_at, now)}) failed${summary.last_message ? `: ${summary.last_message}` : '.'}`
    : '';
  const missing = summary.backup_overdue
    ? {
        title: `No successful backup in the last ${summary.max_age_hours} hours`,
        body: summary.last_success_at
          ? `The last successful backup was ${ago(summary.last_success_at, now)}.${failure ? ` ${failure}` : ''}`
          : summary.configured
            ? `No successful backup has been recorded yet.${failure ? ` ${failure}` : ''}`
            : 'Backups are not set up on this server yet: register the daily backup task.',
      }
    : null;
  const failed =
    !summary.backup_overdue && summary.last_failed
      ? {
          title: 'The last backup attempt failed',
          body: `${failure} The last successful backup was ${ago(summary.last_success_at, now)}.`,
        }
      : null;
  const drill = summary.drill_overdue
    ? {
        title: summary.last_passed_drill_at
          ? `Restore drill older than ${summary.drill_max_age_days} days`
          : 'No restore drill recorded',
        body: summary.last_passed_drill_at
          ? `The last passed drill was ${ago(summary.last_passed_drill_at, now)}. Prove the backups restore: run a drill with the owner's key.`
          : 'Prove the backups restore: run a restore drill with the owner’s backup key.',
      }
    : null;
  return { missing, failed, drill };
}
