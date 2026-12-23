import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { MIGRATION_DIR, classifyMigration, main, migrationVersion } from './predeploy-check.mjs';

function repo(t) {
  const dir = mkdtempSync(join(tmpdir(), 'predeploy-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const git = (...args) =>
    execFileSync('git', ['-C', dir, '-c', 'user.name=t', '-c', 'user.email=t@example.invalid', ...args], {
      encoding: 'utf8',
    }).trim();
  git('init', '-q', '-b', 'main');
  mkdirSync(join(dir, MIGRATION_DIR), { recursive: true });
  const write = (name, sql) => writeFileSync(join(dir, MIGRATION_DIR, name), sql);
  const commit = (message) => {
    git('add', '-A');
    git('commit', '-q', '-m', message);
    return git('rev-parse', 'HEAD');
  };
  write('V1__core.sql', 'CREATE TABLE items (id text PRIMARY KEY, name text);\n');
  write('V2__more.sql', 'CREATE TABLE orders (id text PRIMARY KEY, item_id text, quantity numeric);\n');
  const base = commit('base');
  return { dir, git, write, commit, base };
}

const run = (r, ...args) => main(['--repo', r.dir, ...args]);

test('migration names and versions', () => {
  assert.deepEqual(migrationVersion('V12__x.sql'), [12]);
  assert.deepEqual(migrationVersion('V25_1__fix_it.sql'), [25, 1]);
  assert.equal(migrationVersion('R__view.sql'), null);
  assert.equal(migrationVersion('V3_x.sql'), null);
});

test('classification: expand, contract, tightening, data and locking', () => {
  const cats = (sql) => [...new Set(classifyMigration(sql).map((f) => f.category))].sort();
  assert.deepEqual(
    cats(
      "CREATE TABLE a (id text NOT NULL); CREATE INDEX a_i ON a(id); ALTER TABLE a ADD CONSTRAINT c CHECK (id <> '');",
    ),
    [],
  );
  assert.deepEqual(cats('ALTER TABLE items ADD COLUMN note text;'), []);
  assert.deepEqual(cats("ALTER TABLE items ADD COLUMN kind text NOT NULL DEFAULT 'GOODS';"), []);
  assert.deepEqual(cats('ALTER TABLE items ADD COLUMN kind text NOT NULL;'), ['contract']);
  assert.deepEqual(cats('ALTER TABLE items DROP COLUMN name;'), ['contract']);
  assert.deepEqual(cats('ALTER TABLE items DROP CONSTRAINT items_name_check;'), []);
  assert.deepEqual(cats('ALTER TABLE items RENAME COLUMN name TO title;'), ['contract']);
  assert.deepEqual(cats('ALTER TABLE items RENAME CONSTRAINT a TO b;'), []);
  assert.deepEqual(cats('ALTER TABLE items ALTER COLUMN name TYPE varchar(40);'), ['contract']);
  assert.deepEqual(cats('DROP TABLE old_settings;'), ['contract']);
  assert.deepEqual(cats('DROP VIEW v; CREATE VIEW v AS SELECT 1;'), []);
  assert.deepEqual(cats('ALTER TABLE items ALTER COLUMN name SET NOT NULL;'), ['tightening']);
  assert.deepEqual(cats("ALTER TABLE items ADD CONSTRAINT n CHECK (name <> '') NOT VALID;"), ['tightening']);
  assert.deepEqual(cats("ALTER TABLE items ADD CONSTRAINT n CHECK (name <> '');"), ['locking', 'tightening']);
  assert.deepEqual(cats('CREATE TRIGGER t BEFORE UPDATE ON items FOR EACH ROW EXECUTE FUNCTION f();'), [
    'tightening',
  ]);
  assert.deepEqual(cats('CREATE INDEX items_name ON items(name);'), ['locking']);
  assert.deepEqual(cats("UPDATE items SET name = 'x' WHERE name IS NULL;"), ['data']);
  assert.deepEqual(cats('INSERT INTO audit SELECT * FROM items;'), ['data']);
  assert.deepEqual(cats("INSERT INTO plans VALUES ('a') ON CONFLICT (id) DO UPDATE SET name = 'a';"), []);
  // Statements inside a function body run later, not during the migration; comments are not statements.
  assert.deepEqual(
    cats(
      'CREATE FUNCTION f() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN DELETE FROM items; RETURN NULL; END $$;\n-- DROP TABLE items;',
    ),
    [],
  );
  const [finding] = classifyMigration('/* a\nb */\n\nALTER TABLE items DROP COLUMN name;');
  assert.equal(finding.line, 4);
});

test('a new expand-only migration passes', async (t) => {
  const r = repo(t);
  r.write('V3__notes.sql', 'ALTER TABLE items ADD COLUMN note text;\n');
  const to = r.commit('v3');
  const { status, out } = await run(r, '--from', r.base, '--to', to);
  assert.equal(status, 0, out);
  assert.match(out, /OK +V3__notes\.sql: expand only/);
  assert.match(out, /Result: PASS\n$/);
});

test('an edited released migration fails', async (t) => {
  const r = repo(t);
  r.write('V2__more.sql', 'CREATE TABLE orders (id text PRIMARY KEY);\n');
  const to = r.commit('edit');
  const { status, out } = await run(r, '--from', r.base, '--to', to);
  assert.equal(status, 2);
  assert.match(out, /FAIL +V2__more\.sql was changed after release/);
});

test('a migration older than the deployed one fails (outOfOrder=false)', async (t) => {
  const r = repo(t);
  r.write('V5__later.sql', 'CREATE TABLE later (id text);\n');
  const deployed = r.commit('v5');
  r.write('V4__forgotten.sql', 'CREATE TABLE forgotten (id text);\n');
  const to = r.commit('v4');
  const { status, out } = await run(r, '--from', deployed, '--to', to);
  assert.equal(status, 2);
  assert.match(out, /FAIL +V4__forgotten\.sql is not newer than the deployed V5__later\.sql/);
});

test('a contract migration warns on deploy and fails an app-only rollback', async (t) => {
  const r = repo(t);
  r.write('V3__drop_quantity.sql', 'ALTER TABLE orders DROP COLUMN quantity;\n');
  const to = r.commit('v3');
  const deploy = await run(r, '--from', r.base, '--to', to);
  assert.equal(deploy.status, 1, deploy.out);
  assert.match(
    deploy.out,
    /WARNING +V3__drop_quantity\.sql: contract step \(ALTER TABLE orders DROP COLUMN quantity/,
  );
  const rollback = await run(r, '--from', to, '--to', r.base);
  assert.equal(rollback.status, 2, rollback.out);
  assert.match(rollback.out, /checking an app-only rollback/);
  assert.match(rollback.out, /FAIL +V3__drop_quantity\.sql: contract step/);
});

test('an app-only rollback over expand-only migrations passes', async (t) => {
  const r = repo(t);
  r.write('V3__notes.sql', 'ALTER TABLE items ADD COLUMN note text;\n');
  const deployed = r.commit('v3');
  const { status, out } = await run(r, '--from', deployed, '--to', r.base);
  assert.equal(status, 0, out);
  assert.match(out, /stays ahead of the older build by 1 migration\(s\)/);
  assert.match(out, /"migrationsAhead": true/);
});

test('uncommitted build inputs and a commit off main fail', async (t) => {
  const r = repo(t);
  r.write('V3__wip.sql', 'CREATE TABLE wip (id text);\n');
  const dirty = await run(r, '--from', r.base);
  assert.equal(dirty.status, 2);
  assert.match(dirty.out, /FAIL +uncommitted or untracked changes in the build inputs/);

  r.git('checkout', '-q', '-b', 'feature');
  const feature = r.commit('wip');
  const off = await run(r, '--from', r.base, '--to', feature);
  assert.equal(off.status, 2);
  assert.match(off.out, /is not on main/);
});

test('diverged commits fail', async (t) => {
  const r = repo(t);
  r.write('V3__a.sql', 'CREATE TABLE a (id text);\n');
  const a = r.commit('a');
  r.git('checkout', '-q', '-b', 'other', r.base);
  r.write('V3__b.sql', 'CREATE TABLE b (id text);\n');
  const b = r.commit('b');
  const { status, out } = await run(r, '--from', a, '--to', b, '--branch', 'other');
  assert.equal(status, 2);
  assert.match(out, /have diverged/);
});

test('backup folder: fresh and matching, stale, wrong checksum, missing checksum', async (t) => {
  const r = repo(t);
  const dir = join(r.dir, 'backups');
  mkdirSync(dir);
  const name = 'dexlanka-20261223T010000Z.dump.age';
  const file = join(dir, name);
  writeFileSync(file, 'encrypted bytes');
  writeFileSync(`${file}.sha256`, `${createHash('sha256').update('encrypted bytes').digest('hex')}\n`);

  const fresh = await run(r, '--from', r.base, '--backup-dir', dir);
  assert.equal(fresh.status, 0, fresh.out);
  assert.match(fresh.out, /matches its checksum/);

  const old = new Date(Date.now() - 5 * 3_600_000);
  utimesSync(file, old, old);
  const stale = await run(r, '--from', r.base, '--backup-dir', dir);
  assert.equal(stale.status, 2);
  assert.match(stale.out, /h old \(limit 2 h\)/);
  const allowed = await run(r, '--from', r.base, '--backup-dir', dir, '--max-backup-age-hours', '6');
  assert.equal(allowed.status, 0, allowed.out);

  writeFileSync(`${file}.sha256`, `${'0'.repeat(64)}\n`);
  const wrong = await run(r, '--from', r.base, '--backup-dir', dir, '--max-backup-age-hours', '6');
  assert.equal(wrong.status, 2);
  assert.match(wrong.out, /does not match its \.sha256/);

  rmSync(`${file}.sha256`);
  const missing = await run(r, '--from', r.base, '--backup-dir', dir, '--max-backup-age-hours', '6');
  assert.equal(missing.status, 2);
  assert.match(missing.out, /\.sha256 is missing/);

  const empty = join(r.dir, 'none');
  mkdirSync(empty);
  const none = await run(r, '--from', r.base, '--backup-dir', empty);
  assert.equal(none.status, 2);
  assert.match(none.out, /no encrypted backup/);
});

test('invalid options exit 3; the CLI sets its exit code', async (t) => {
  const r = repo(t);
  assert.equal((await main(['--repo', r.dir])).status, 3);
  assert.equal((await run(r, '--from', 'no-such-commit')).status, 3);
  assert.equal((await run(r, '--from', r.base, '--max-backup-age-hours', '0')).status, 3);
  assert.equal((await main(['--unknown'])).status, 3);
  r.write('V3__drop.sql', 'DROP TABLE orders;\n');
  const to = r.commit('drop');
  let code = 0;
  try {
    execFileSync(
      process.execPath,
      ['scripts/predeploy-check.mjs', '--repo', r.dir, '--from', to, '--to', r.base],
      {
        stdio: 'pipe',
      },
    );
  } catch (error) {
    code = error.status;
  }
  assert.equal(code, 2);
});
