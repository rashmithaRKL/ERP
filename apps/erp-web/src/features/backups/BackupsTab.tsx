import { motion } from 'motion/react';
import {
  ArchiveRestore,
  CalendarClock,
  DatabaseBackup,
  FlaskConical,
  Info,
  ShieldCheck,
  TriangleAlert,
} from 'lucide-react';
import { Empty, Panel, Stat, Table } from '../../components';
import type { Column } from '../../components';
import type { Row } from '../../lib/api';
import { fmt, text } from '../../lib/format';
import { stagger } from '../../motion/motion';
import { dateTime } from '../admin/api';
import { QueryState, Tone } from '../admin/shared';
import { useBackups } from './api';
import { ago, backupAttention, formatBytes, formatDuration } from './backupStatus';
import type { BackupDrill, BackupsOverview } from './backupStatus';
import './backups.css';

const LABELS: Record<string, string> = {
  daily: 'Daily',
  manual: 'Manual',
  'pre-upgrade': 'Before upgrade',
  'pre-restore': 'Before restore',
};

const VERIFICATION: Record<string, string> = {
  CHECKSUM_AND_HEADER: 'Checksum and header',
  DECRYPTED: 'Decrypted',
  DECRYPTED_ARCHIVE_LISTED: 'Decrypted and listed',
};

function fileName(path: string | undefined) {
  return path ? path.split(/[\\/]/).pop() || path : '—';
}

const historyColumns: Column[] = [
  { label: 'Finished', render: (r) => <time dateTime={text(r.at)}>{dateTime(r.at)}</time> },
  {
    label: 'Result',
    render: (r) =>
      r.result === 'SUCCESS' ? <Tone tone="green">Succeeded</Tone> : <Tone tone="red">Failed</Tone>,
  },
  { label: 'Kind', render: (r) => LABELS[text(r.label)] ?? text(r.label) },
  { label: 'Size', render: (r) => formatBytes(r.sizeBytes as number | undefined) },
  {
    label: 'Took',
    render: (r) =>
      r.durationSeconds === null || r.durationSeconds === undefined
        ? '—'
        : formatDuration(Number(r.durationSeconds)),
  },
  { label: 'Schema', render: (r) => text(r.schemaVersion) || '—' },
  { label: 'Verified', render: (r) => VERIFICATION[text(r.verification)] ?? '—' },
  {
    label: 'Backup file or problem',
    render: (r) => (
      <span
        className={`notes-cell ${r.result === 'SUCCESS' ? '' : 'bkp-problem'}`}
        title={text(r.result === 'SUCCESS' ? r.file : r.message)}
      >
        {r.result === 'SUCCESS' ? fileName(text(r.file)) : text(r.message) || 'Failed'}
      </span>
    ),
  },
];

/** Administration → Backups (V35, administrators): backup health, history, the last restore drill and how to restore. */
export function BackupsTab() {
  const backups = useBackups();
  return (
    <div className="admin-section">
      <QueryState pending={backups.isPending} error={backups.error} retry={() => backups.refetch()}>
        {backups.data && <Backups data={backups.data} />}
      </QueryState>
    </div>
  );
}

function Backups({ data }: { data: BackupsOverview }) {
  const now = new Date(data.checkedAt);
  const health = data.health;
  const attention = backupAttention(health, now);
  const last = data.lastSuccess;
  const drill = data.lastDrill;
  const rows = data.history.map((r, i) => ({ ...r, id: `${r.at ?? ''}-${i}` }) as unknown as Row);
  return (
    <>
      {data.demo && (
        <div className="adm-note bkp-note">
          <FlaskConical size={16} />
          <span>
            <strong>Demo status: sample values.</strong> Nothing is backed up in the demo workspace. On a
            customer server this section shows the scheduled encrypted backups and restore drills that the
            Windows server scripts record.
          </span>
        </div>
      )}
      {!data.configured && !data.demo && (
        <div className="adm-note warning bkp-note">
          <TriangleAlert size={16} />
          <span>
            <strong>No backup status found.</strong> This server has no backup record
            {data.statusFile ? (
              <>
                {' '}
                at <code>{data.statusFile}</code>
              </>
            ) : null}
            . Install the owner’s backup public key and register the daily backup task (see “Setting up
            backups” below).
          </span>
        </div>
      )}
      {data.readError && (
        <div className="adm-note danger bkp-note" role="alert">
          <TriangleAlert size={16} />
          <span>{data.readError}</span>
        </div>
      )}
      {[attention.missing, attention.failed, attention.drill]
        .filter((a): a is { title: string; body: string } => !!a)
        .map((a) => (
          <div
            key={a.title}
            className={`adm-note ${a === attention.missing ? 'danger' : 'warning'} bkp-note`}
          >
            <TriangleAlert size={16} />
            <span>
              <strong>{a.title}.</strong> {a.body}
            </span>
          </div>
        ))}

      <motion.div className="stats-grid bkp-stats" variants={stagger} initial="hidden" animate="visible">
        <Stat
          label="Last successful backup"
          value={last?.at ? ago(last.at, now) : 'Never'}
          icon={DatabaseBackup}
          tone={health.backup_overdue ? 'amber' : 'green'}
          note={last?.at ? `${dateTime(last.at)} · ${formatBytes(last.sizeBytes)}` : 'No backup recorded'}
        />
        <Stat
          label="Next backup"
          value={health.next_backup_at ? dateTime(health.next_backup_at) : 'Not scheduled'}
          icon={CalendarClock}
          tone={health.next_backup_at ? 'neutral' : 'amber'}
          note={
            data.schedule?.dailyAt
              ? `Daily at ${data.schedule.dailyAt} (server time)`
              : 'Register the daily task'
          }
        />
        <Stat
          label="Last restore drill"
          value={drill?.at ? (drill.result === 'PASSED' ? 'Passed' : 'Failed') : 'None yet'}
          icon={ArchiveRestore}
          tone={health.drill_overdue || drill?.result === 'FAILED' ? 'amber' : 'green'}
          note={
            drill?.at
              ? `${ago(drill.at, now)} · RPO ${formatDuration(drill.rpoSeconds)} · RTO ${formatDuration(drill.rtoSeconds)}`
              : `Due every ${health.drill_max_age_days} days`
          }
        />
        <Stat
          label="Retention"
          value={
            data.retention?.keepDaily
              ? `${fmt(data.retention.keepDaily)} daily · ${fmt(data.retention.keepWeekly)} weekly`
              : '—'
          }
          icon={ShieldCheck}
          note={
            data.retention?.at
              ? `${fmt(data.retention.kept)} kept · ${fmt(data.retention.deleted)} removed ${ago(data.retention.at, now)}`
              : 'Applied after each daily backup'
          }
        />
      </motion.div>

      <Panel
        title="Recent backups"
        subtitle="Encrypted with the owner’s public key (AES-256-GCM, RSA-OAEP) and verified after writing. Newest first."
      >
        {rows.length ? (
          <Table rows={rows} columns={historyColumns} pageSize={10} label="Recent backups" />
        ) : (
          <Empty title="No backups recorded yet" body="The first scheduled backup appears here." />
        )}
      </Panel>

      <div className="bkp-grid">
        <DrillPanel drill={drill} passed={data.lastPassedDrill} now={now} />
        <RestorePanel />
      </div>
    </>
  );
}

function DrillPanel({
  drill,
  passed,
  now,
}: {
  drill: BackupDrill | null;
  passed: BackupDrill | null;
  now: Date;
}) {
  return (
    <Panel
      title="Last restore drill"
      subtitle="A drill restores a backup into a separate database, checks it and starts the application on it."
    >
      {drill?.at ? (
        <dl className="bkp-facts">
          <div>
            <dt>Result</dt>
            <dd>
              {drill.result === 'PASSED' ? <Tone tone="green">Passed</Tone> : <Tone tone="red">Failed</Tone>}{' '}
              <time dateTime={drill.at}>
                {dateTime(drill.at)} ({ago(drill.at, now)})
              </time>
            </dd>
          </div>
          <div>
            <dt>RPO</dt>
            <dd>
              {formatDuration(drill.rpoSeconds)} <span>age of the backup when the drill started</span>
            </dd>
          </div>
          <div>
            <dt>RTO</dt>
            <dd>
              {formatDuration(drill.rtoSeconds)}{' '}
              <span>from the start of the restore until the application was healthy</span>
            </dd>
          </div>
          <div>
            <dt>Backup</dt>
            <dd className="bkp-path" title={drill.backupFile}>
              {fileName(drill.backupFile)}
              {drill.backupCreatedAt && <span> · snapshot {dateTime(drill.backupCreatedAt)}</span>}
            </dd>
          </div>
          {drill.message && (
            <div>
              <dt>Outcome</dt>
              <dd>{drill.message}</dd>
            </div>
          )}
          {drill.report && (
            <div>
              <dt>Report</dt>
              <dd className="bkp-path" title={drill.report}>
                {drill.report}
              </dd>
            </div>
          )}
          {drill.result !== 'PASSED' && passed?.at && (
            <div>
              <dt>Last passed</dt>
              <dd>{dateTime(passed.at)}</dd>
            </div>
          )}
        </dl>
      ) : (
        <Empty
          title="No restore drill yet"
          body="Run one with the owner’s backup key to prove that the backups restore."
        />
      )}
    </Panel>
  );
}

function RestorePanel() {
  const scripts = 'C:\\Program Files\\DexLanka ERP\\scripts';
  return (
    <Panel
      title="How to restore"
      subtitle="Restores run on the server with the owner’s offline backup key; there is deliberately no restore button here."
    >
      <ol className="bkp-steps">
        <li>
          Bring the <strong>backup private key</strong> (the owner’s USB drive) and its passphrase to the
          server. Never copy the key onto the server.
        </li>
        <li>
          Open <strong>Windows PowerShell as administrator</strong> on the server.
        </li>
        <li>
          <strong>Drill</strong> (safe at any time; the live database is not touched):
          <code>{`& "${scripts}\\Restore-ErpDatabase.ps1" -PrivateKeyFile E:\\dexlanka-backup-<key>.private.json -Drill`}</code>
        </li>
        <li>
          <strong>Recover the live database</strong> from the newest backup (or add{' '}
          <code className="inline">-BackupFile &lt;path&gt;</code>):
          <code>{`& "${scripts}\\Restore-ErpDatabase.ps1" -PrivateKeyFile E:\\dexlanka-backup-<key>.private.json -ReplaceLive`}</code>
          It first backs up the current database, restores into a new database, checks the schema, row counts
          and ledgers, starts the application on it, and only then swaps it in. The replaced database is kept.
        </li>
      </ol>
      <div className="adm-note bkp-note bkp-inline-note">
        <Info size={16} />
        <span>
          <strong>Setting up backups:</strong> create the owner’s key pair with{' '}
          <code className="inline">New-ErpBackupKey.ps1</code> (on a removable drive), then register the daily
          task with <code className="inline">Register-ErpBackupTask.ps1</code>. The full runbook, key custody
          and the upgrade/rollback procedure are in the operations guide.
        </span>
      </div>
    </Panel>
  );
}
