// MB-14b: read-only checks before a deploy or an app-only rollback (docs/operations/DEPLOY_ROLLBACK.md). Reads git and,
// optionally, the backup folder; changes nothing, starts nothing, connects to no server or database.
//
//   node scripts/predeploy-check.mjs --from <deployed commit> [--to <commit, default HEAD>]
//   node scripts/predeploy-check.mjs --from <deployed> --to <candidate> --backup-dir /srv/backups --max-backup-age-hours 2
//   node scripts/predeploy-check.mjs --from <deployed> --to <older commit>     # an app-only rollback: is it safe?
//
// One line per finding (OK, INFO, WARNING, FAIL); exit 0 when all are fine, 1 with a warning, 2 with a failure, 3 for
// invalid options. The migration classification is a heuristic over the SQL text: a person still reads every migration.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { createReadStream, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

export const MIGRATION_DIR = 'services/erp-api/src/main/resources/db/migration';
// What the images are built from (infrastructure/docker/Dockerfile.*, the compose files): an uncommitted change here
// would be built into a release that no commit describes.
const BUILD_INPUTS = [
  'services/erp-api',
  'apps/erp-web',
  'infrastructure',
  'compose.yaml',
  'compose.hosted.yaml',
  'compose.staging.yaml',
  'package.json',
  'package-lock.json',
];

const usage = `Usage: node scripts/predeploy-check.mjs --from <deployed commit> [--to <commit>] [--repo <dir>]
         [--branch <name>] [--backup-dir <dir> [--max-backup-age-hours <h>]]

Read-only checks before a deploy (--to is newer than --from) or an app-only rollback (--to is older):
git state, the migrations between the two commits (edited or out-of-order files, and whether an older build
can still run on the newer schema) and, with --backup-dir, that a fresh encrypted backup with a matching
checksum exists. Exit 0 all fine, 1 warnings, 2 failures, 3 invalid options.`;

const LEVELS = { OK: 0, INFO: 0, WARNING: 1, FAIL: 2 };

class Report {
  lines = [];
  status = 0;
  add(level, text) {
    this.lines.push(`${level.padEnd(8)} ${text}`);
    this.status = Math.max(this.status, LEVELS[level]);
  }
}

function git(repo, args, { allowFail = false } = {}) {
  try {
    return execFileSync('git', ['-C', repo, ...args], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
      maxBuffer: 64 * 1024 * 1024,
    });
  } catch (error) {
    if (allowFail) return null;
    throw error;
  }
}

function isAncestor(repo, a, b) {
  return git(repo, ['merge-base', '--is-ancestor', a, b], { allowFail: true }) !== null;
}

/** `V12__x.sql` -> [12]; `V25_1__x.sql` -> [25, 1]; anything else -> null. */
export function migrationVersion(fileName) {
  const match = /^V(\d+(?:[._]\d+)*)__\w[\w-]*\.sql$/.exec(fileName);
  return match ? match[1].split(/[._]/).map(Number) : null;
}

export function compareVersions(a, b) {
  for (let i = 0; i < Math.max(a.length, b.length); i += 1) {
    const d = (a[i] ?? 0) - (b[i] ?? 0);
    if (d !== 0) return d;
  }
  return 0;
}

/** Comments blanked; the bodies of CREATE FUNCTION/PROCEDURE blanked (their DML runs later, not now). Line breaks stay. */
function executableSql(sql) {
  const blank = (text) => text.replace(/[^\n]/g, ' ');
  return sql
    .replace(/\/\*[\s\S]*?\*\//g, blank)
    .replace(/--[^\n]*/g, blank)
    .replace(
      /(CREATE\s+(?:OR\s+REPLACE\s+)?(?:FUNCTION|PROCEDURE)\b[\s\S]*?\bAS\s+)(\$\w*\$)([\s\S]*?)\2/gi,
      (_, head, tag, body) => `${head}${blank(tag)}${blank(body)}${blank(tag)}`,
    );
}

function lineOf(text, index) {
  return text.slice(0, index).split('\n').length;
}

const IDENT = String.raw`(?:"[^"]+"|[a-z_][\w$]*)`;
const QUALIFIED = String.raw`(?:${IDENT}\.)?${IDENT}`;

function plainName(name) {
  return name.replace(/"/g, '').split('.').pop().toLowerCase();
}

/**
 * Findings for one migration. Categories:
 *  contract   an older build may fail on the new schema (a dropped or renamed table/column, a changed column type,
 *             a NOT NULL column added without a default): an app-only rollback is unsafe;
 *  tightening the new schema refuses writes an older build may still make (constraints, triggers, policies, NOT NULL);
 *  data       rows are changed now (UPDATE, DELETE, TRUNCATE, INSERT ... SELECT backfills);
 *  locking    a lock on an existing table while it runs (an index or a validated constraint on it, LOCK TABLE).
 */
export function classifyMigration(sql) {
  const text = executableSql(sql);
  const findings = [];
  const created = new Set();
  for (const m of text.matchAll(
    new RegExp(
      String.raw`\bCREATE\s+(?:OR\s+REPLACE\s+)?(?:UNLOGGED\s+)?(?:TABLE|VIEW|MATERIALIZED\s+VIEW)\s+(?:IF\s+NOT\s+EXISTS\s+)?(${QUALIFIED})`,
      'gi',
    ),
  )) {
    created.add(plainName(m[1]));
  }
  const add = (category, index, what) => findings.push({ category, line: lineOf(text, index), what });

  for (const m of text.matchAll(
    new RegExp(
      String.raw`\bDROP\s+(TABLE|VIEW|MATERIALIZED\s+VIEW|TYPE|SEQUENCE|SCHEMA)\s+(?:IF\s+EXISTS\s+)?(${QUALIFIED})`,
      'gi',
    ),
  )) {
    if (!created.has(plainName(m[2])))
      add('contract', m.index, `DROP ${m[1].toUpperCase()} ${plainName(m[2])}`);
  }

  for (const m of text.matchAll(
    new RegExp(String.raw`\bALTER\s+TABLE\s+(?:IF\s+EXISTS\s+)?(?:ONLY\s+)?(${QUALIFIED})([\s\S]*?);`, 'gi'),
  )) {
    const table = plainName(m[1]);
    const body = m[2];
    const at = m.index;
    const isNew = created.has(table);
    for (const c of body.matchAll(
      /\bDROP\s+(?!CONSTRAINT\b|DEFAULT\b|NOT\s+NULL\b|IDENTITY\b|EXPRESSION\b)(?:COLUMN\s+)?(?:IF\s+EXISTS\s+)?("?[a-z_][\w$]*"?)/gi,
    )) {
      if (!isNew) add('contract', at, `ALTER TABLE ${table} DROP COLUMN ${c[1].replace(/"/g, '')}`);
    }
    if (/\bRENAME\s+TO\b/i.test(body)) add('contract', at, `ALTER TABLE ${table} RENAME TO`);
    else if (/\bRENAME\s+(?!CONSTRAINT\b)(?:COLUMN\s+)?/i.test(body) && !isNew)
      add('contract', at, `ALTER TABLE ${table} RENAME COLUMN`);
    if (/\bALTER\s+(?:COLUMN\s+)?\S+\s+(?:SET\s+DATA\s+)?TYPE\b/i.test(body) && !isNew) {
      add('contract', at, `ALTER TABLE ${table} ALTER COLUMN ... TYPE`);
    }
    for (const c of body.matchAll(
      /\bADD\s+(?:COLUMN\s+)?(?:IF\s+NOT\s+EXISTS\s+)?(?!CONSTRAINT\b|PRIMARY\b|UNIQUE\b|CHECK\b|FOREIGN\b|EXCLUDE\b)("?[a-z_][\w$]*"?)([^,]*)/gi,
    )) {
      const definition = c[2];
      if (!isNew && /\bNOT\s+NULL\b/i.test(definition) && !/\bDEFAULT\b|\bGENERATED\b/i.test(definition)) {
        add(
          'contract',
          at,
          `ALTER TABLE ${table} ADD COLUMN ${c[1].replace(/"/g, '')} NOT NULL without a default`,
        );
      }
    }
    if (!isNew) {
      if (/\bSET\s+NOT\s+NULL\b/i.test(body)) add('tightening', at, `ALTER TABLE ${table} ... SET NOT NULL`);
      if (/\bADD\s+(?:CONSTRAINT\b|PRIMARY\b|UNIQUE\b|CHECK\b|FOREIGN\b|EXCLUDE\b)/i.test(body)) {
        add('tightening', at, `ALTER TABLE ${table} ADD CONSTRAINT`);
        if (!/\bNOT\s+VALID\b/i.test(body))
          add('locking', at, `ALTER TABLE ${table} ADD CONSTRAINT (validated now)`);
      }
      if (/\bENABLE\s+(?:FORCE\s+)?ROW\s+LEVEL\s+SECURITY\b|\bFORCE\s+ROW\s+LEVEL\s+SECURITY\b/i.test(body)) {
        add('tightening', at, `ALTER TABLE ${table} ... ROW LEVEL SECURITY`);
      }
    }
  }

  for (const m of text.matchAll(
    new RegExp(
      String.raw`\bCREATE\s+(?:CONSTRAINT\s+)?TRIGGER\s+${IDENT}[\s\S]*?\bON\s+(${QUALIFIED})`,
      'gi',
    ),
  )) {
    if (!created.has(plainName(m[1]))) add('tightening', m.index, `CREATE TRIGGER on ${plainName(m[1])}`);
  }
  for (const m of text.matchAll(
    new RegExp(String.raw`\bCREATE\s+POLICY\s+${IDENT}\s+ON\s+(${QUALIFIED})`, 'gi'),
  )) {
    if (!created.has(plainName(m[1]))) add('tightening', m.index, `CREATE POLICY on ${plainName(m[1])}`);
  }
  for (const m of text.matchAll(
    new RegExp(
      String.raw`\bCREATE\s+(UNIQUE\s+)?INDEX\s+(CONCURRENTLY\s+)?(?:IF\s+NOT\s+EXISTS\s+)?(?:${IDENT}\s+)?ON\s+(?:ONLY\s+)?(${QUALIFIED})`,
      'gi',
    ),
  )) {
    const table = plainName(m[3]);
    if (created.has(table)) continue;
    if (m[1]) add('tightening', m.index, `CREATE UNIQUE INDEX on ${table}`);
    if (!m[2])
      add('locking', m.index, `CREATE INDEX on existing table ${table} (blocks its writes while it builds)`);
  }
  for (const m of text.matchAll(new RegExp(String.raw`\bLOCK\s+(?:TABLE\s+)?(${QUALIFIED})`, 'gi'))) {
    add('locking', m.index, `LOCK TABLE ${plainName(m[1])}`);
  }
  for (const m of text.matchAll(
    new RegExp(String.raw`\b(UPDATE|DELETE\s+FROM|TRUNCATE(?:\s+TABLE)?)\s+(?:ONLY\s+)?(${QUALIFIED})`, 'gi'),
  )) {
    const verb = m[1].toUpperCase().split(/\s+/)[0];
    const table = plainName(m[2]);
    if (verb === 'UPDATE' && table === 'set') continue; // "ON CONFLICT ... DO UPDATE SET"
    if (/\bDO\s*$/i.test(text.slice(Math.max(0, m.index - 12), m.index))) continue;
    if (
      /\bFOR\s+(?:EACH\s+ROW\s+)?$|\bOF\s*$|\bON\s*$|\bBEFORE\s*$|\bAFTER\s*$|\bOR\s*$/i.test(
        text.slice(Math.max(0, m.index - 20), m.index),
      )
    )
      continue;
    add('data', m.index, `${verb} ${table}`);
  }
  for (const m of text.matchAll(
    new RegExp(String.raw`\bINSERT\s+INTO\s+(${QUALIFIED})[^;]*?\bSELECT\b`, 'gi'),
  )) {
    add('data', m.index, `INSERT INTO ${plainName(m[1])} ... SELECT (backfill)`);
  }
  return findings;
}

function categoriesOf(findings) {
  return new Set(findings.map((f) => f.category));
}

function summarize(findings, category) {
  return findings
    .filter((f) => f.category === category)
    .map((f) => `${f.what} (line ${f.line})`)
    .slice(0, 4)
    .join('; ');
}

function checkGit(report, repo, from, to, toArg, branch) {
  if (toArg === 'HEAD') {
    const dirty = git(repo, ['status', '--porcelain', '--untracked-files=all', '--', ...BUILD_INPUTS]).trim();
    if (dirty) {
      const count = dirty.split('\n').length;
      report.add(
        'FAIL',
        `uncommitted or untracked changes in the build inputs (${count} path(s)); deploy a commit, not a working tree`,
      );
    } else {
      report.add('OK', 'the build inputs have no uncommitted or untracked changes');
    }
  }
  if (branch) {
    if (git(repo, ['rev-parse', '--verify', '--quiet', `${branch}^{commit}`], { allowFail: true }) === null) {
      report.add('WARNING', `branch ${branch} not found here; cannot check that ${toArg} was merged`);
    } else if (isAncestor(repo, to, branch)) {
      report.add('OK', `${toArg} is on ${branch}`);
    } else {
      report.add(
        'FAIL',
        `${toArg} is not on ${branch}: deploy only commits merged to ${branch} with green checks`,
      );
    }
  }
}

function migrationFiles(repo, commit) {
  const out = git(repo, ['ls-tree', '--name-only', `${commit}:${MIGRATION_DIR}`], { allowFail: true });
  return out === null ? [] : out.split('\n').filter(Boolean);
}

function newest(files) {
  let best = null;
  for (const name of files) {
    const version = migrationVersion(name);
    if (version && (!best || compareVersions(version, best.version) > 0)) best = { name, version };
  }
  return best;
}

function readSql(repo, commit, name) {
  return git(repo, ['show', `${commit}:${MIGRATION_DIR}/${name}`]);
}

function checkDeploy(report, repo, from, to) {
  const changes = git(repo, ['diff', '--name-status', '--no-renames', from, to, '--', MIGRATION_DIR])
    .split('\n')
    .filter(Boolean)
    .map((line) => {
      const [status, path] = line.split('\t');
      return { status, name: path.slice(MIGRATION_DIR.length + 1) };
    });
  const edited = changes.filter((c) => c.status !== 'A');
  for (const c of edited) {
    report.add(
      'FAIL',
      `${c.name} was ${c.status === 'D' ? 'deleted' : 'changed'} after release: Flyway's checksum validation stops the migrate step; fix forward with a new version`,
    );
  }
  const added = changes.filter((c) => c.status === 'A').map((c) => c.name);
  const deployed = newest(migrationFiles(repo, from));
  if (added.length === 0) {
    report.add(
      'OK',
      `no new migrations (database stays at ${deployed ? deployed.name : 'no migration'}); an app-only rollback stays possible`,
    );
    return;
  }
  const sorted = [];
  for (const name of added) {
    const version = migrationVersion(name);
    if (!version) {
      report.add('FAIL', `${name}: not a versioned migration name (V<N>__summary.sql)`);
      continue;
    }
    sorted.push({ name, version });
  }
  sorted.sort((a, b) => compareVersions(a.version, b.version));
  for (const m of sorted) {
    if (deployed && compareVersions(m.version, deployed.version) <= 0) {
      report.add(
        'FAIL',
        `${m.name} is not newer than the deployed ${deployed.name}: Flyway runs with outOfOrder=false, so the migrate step refuses it`,
      );
    }
  }
  report.add('INFO', `${sorted.length} new migration(s): ${sorted.map((m) => m.name).join(', ')}`);
  let contract = false;
  for (const m of sorted) {
    const findings = classifyMigration(readSql(repo, to, m.name));
    const cats = categoriesOf(findings);
    if (cats.has('contract')) {
      contract = true;
      report.add(
        'WARNING',
        `${m.name}: contract step (${summarize(findings, 'contract')}): after it, rollback is restore-from-backup or a forward fix, not app-only`,
      );
    } else {
      report.add('OK', `${m.name}: expand only, as far as the SQL text shows`);
    }
    if (cats.has('tightening'))
      report.add('INFO', `${m.name}: tightens writes: ${summarize(findings, 'tightening')}`);
    if (cats.has('data')) report.add('INFO', `${m.name}: changes rows now: ${summarize(findings, 'data')}`);
    if (cats.has('locking'))
      report.add('INFO', `${m.name}: locks existing tables while it runs: ${summarize(findings, 'locking')}`);
  }
  report.add(
    contract ? 'WARNING' : 'INFO',
    contract
      ? 'this release has a contract migration: owner sign-off, a maintenance window and a fresh backup with a restore drill before production'
      : 'this release migrates: take a backup right before the migrate step (--backup-dir checks it)',
  );
}

function checkRollback(report, repo, from, to) {
  const target = newest(migrationFiles(repo, to));
  const ahead = migrationFiles(repo, from)
    .map((name) => ({ name, version: migrationVersion(name) }))
    .filter((m) => m.version && (!target || compareVersions(m.version, target.version) > 0))
    .sort((a, b) => compareVersions(a.version, b.version));
  report.add('INFO', `${to.slice(0, 12)} is older than the deployed commit: checking an app-only rollback`);
  if (ahead.length === 0) {
    report.add('OK', 'no migration between the two builds: an app-only rollback needs no database change');
    return;
  }
  report.add(
    'INFO',
    `the database stays ahead of the older build by ${ahead.length} migration(s) (${ahead.map((m) => m.name).join(', ')}); its readiness reports "migrationsAhead": true`,
  );
  for (const m of ahead) {
    const findings = classifyMigration(readSql(repo, from, m.name));
    const cats = categoriesOf(findings);
    if (cats.has('contract')) {
      report.add(
        'FAIL',
        `${m.name}: contract step (${summarize(findings, 'contract')}): the older build may fail on this schema; restore from backup or fix forward instead`,
      );
    } else if (cats.has('tightening') || cats.has('data')) {
      report.add(
        'WARNING',
        `${m.name}: ${[summarize(findings, 'tightening'), summarize(findings, 'data')].filter(Boolean).join('; ')}: the older build may hit these; rehearse the rollback on staging first`,
      );
    } else {
      report.add('OK', `${m.name}: expand only, as far as the SQL text shows`);
    }
  }
}

async function sha256(file) {
  const hash = createHash('sha256');
  for await (const chunk of createReadStream(file)) hash.update(chunk);
  return hash.digest('hex');
}

async function checkBackup(report, dir, maxAgeHours, now = Date.now()) {
  let entries;
  try {
    entries = readdirSync(dir);
  } catch {
    report.add('FAIL', `backup folder ${dir} cannot be read`);
    return;
  }
  const backups = entries
    .filter((name) => /^dexlanka-\d{8}T\d{6}Z\.dump\.age$/.test(name))
    .map((name) => ({ name, path: join(dir, name), stat: statSync(join(dir, name)) }))
    .sort((a, b) => b.stat.mtimeMs - a.stat.mtimeMs);
  if (backups.length === 0) {
    report.add(
      'FAIL',
      `no encrypted backup (dexlanka-<time>.dump.age) in ${dir}: run scripts/backup.sh first`,
    );
    return;
  }
  const latest = backups[0];
  const ageHours = (now - latest.stat.mtimeMs) / 3_600_000;
  if (ageHours > maxAgeHours) {
    report.add(
      'FAIL',
      `newest backup ${latest.name} is ${ageHours.toFixed(1)} h old (limit ${maxAgeHours} h): take a new one right before the migrate step`,
    );
  } else {
    report.add('OK', `newest backup ${latest.name} is ${ageHours.toFixed(1)} h old`);
  }
  if (latest.stat.size === 0) report.add('FAIL', `${latest.name} is empty`);
  let expected = null;
  try {
    expected = readFileSync(`${latest.path}.sha256`, 'utf8').trim();
  } catch {
    // missing: reported below
  }
  if (!expected) {
    report.add('FAIL', `${latest.name}.sha256 is missing: the restore script refuses a backup without it`);
  } else if (expected !== (await sha256(latest.path))) {
    report.add('FAIL', `${latest.name} does not match its .sha256: do not rely on it`);
  } else {
    report.add('OK', `${latest.name} matches its checksum (decryption is proved only by a restore drill)`);
  }
}

function readOptions(argv) {
  const { values } = parseArgs({
    args: argv,
    options: {
      from: { type: 'string' },
      to: { type: 'string', default: 'HEAD' },
      repo: { type: 'string' },
      branch: { type: 'string', default: 'main' },
      'backup-dir': { type: 'string' },
      'max-backup-age-hours': { type: 'string', default: '2' },
      help: { type: 'boolean', default: false },
    },
  });
  if (values.help) return { help: true };
  if (!values.from) throw new Error('--from (the commit running now) is required.');
  const maxAge = Number(values['max-backup-age-hours']);
  if (!Number.isFinite(maxAge) || maxAge <= 0 || maxAge > 720) {
    throw new Error('--max-backup-age-hours must be a number above 0 and at most 720.');
  }
  return {
    from: values.from,
    to: values.to,
    repo: resolve(values.repo ?? join(dirname(fileURLToPath(import.meta.url)), '..')),
    branch: values.branch,
    backupDir: values['backup-dir'],
    maxAge,
  };
}

export async function main(argv) {
  let options;
  try {
    options = readOptions(argv);
  } catch (error) {
    return { status: 3, out: '', err: `${error.message}\n${usage}\n` };
  }
  if (options.help) return { status: 0, out: `${usage}\n`, err: '' };
  const resolveCommit = (ref) =>
    git(options.repo, ['rev-parse', '--verify', '--quiet', `${ref}^{commit}`], { allowFail: true })?.trim();
  const from = resolveCommit(options.from);
  const to = resolveCommit(options.to);
  if (!from || !to) {
    return {
      status: 3,
      out: '',
      err: `${!from ? '--from' : '--to'} is not a commit in ${options.repo}\n${usage}\n`,
    };
  }
  const report = new Report();
  report.add('INFO', `from ${from.slice(0, 12)} to ${to.slice(0, 12)}`);
  checkGit(report, options.repo, from, to, options.to, options.branch);
  if (from === to) {
    report.add('OK', 'the same commit: a redeploy, no migration');
  } else if (isAncestor(options.repo, from, to)) {
    checkDeploy(report, options.repo, from, to);
  } else if (isAncestor(options.repo, to, from)) {
    checkRollback(report, options.repo, from, to);
  } else {
    report.add(
      'FAIL',
      'the two commits have diverged: deploy a descendant of the running commit (or its ancestor for a rollback)',
    );
  }
  if (options.backupDir) await checkBackup(report, options.backupDir, options.maxAge);
  const verdict = ['PASS', 'PASS WITH WARNINGS', 'FAIL'][report.status];
  return { status: report.status, out: `${report.lines.join('\n')}\nResult: ${verdict}\n`, err: '' };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const { status, out, err } = await main(process.argv.slice(2));
  process.stdout.write(out);
  process.stderr.write(err);
  process.exitCode = status;
}
