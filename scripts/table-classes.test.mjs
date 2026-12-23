import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { REGISTER, check, migratedRelations, registerRows } from './table-classes.mjs';

function migrations(t, files) {
  const dir = mkdtempSync(join(tmpdir(), 'table-classes-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  for (const [file, sql] of Object.entries(files)) writeFileSync(join(dir, file), sql);
  return dir;
}

const row = (table, from) => `| \`${table}\` | tenant-owned | business | \`tenant_id\` | required | — | no | workspace | ${from} | |`;
const flyway = row('flyway_schema_history', 'Flyway');

test('follows creates, renames and drops across migrations in numeric order', (t) => {
  const dir = migrations(t, {
    'V10__later.sql': 'DROP TABLE IF EXISTS old_settings, "scratch" CASCADE;\nALTER TABLE drafts RENAME TO documents;',
    'V2__first.sql': `-- CREATE TABLE commented_out (id text);
      /* CREATE TABLE also_commented (id text); */
      CREATE TABLE items (id text);
      create table if not exists old_settings (id text);
      CREATE TABLE scratch (id text);
      CREATE TABLE drafts (id text);
      CREATE OR REPLACE VIEW item_view AS SELECT * FROM items;`,
    'notes.txt': 'CREATE TABLE ignored (id text);',
  });
  assert.deepEqual(
    Object.fromEntries(migratedRelations(dir)),
    { items: 'V2', item_view: 'V2', documents: 'V2' },
  );
});

test('the register agrees with the migrations', () => {
  const rows = registerRows([flyway, row('items', 'V2'), '| `items` | not | a | row |'].join('\n'));
  assert.deepEqual(rows.map((r) => r.table), ['flyway_schema_history', 'items']);
  assert.deepEqual(check(new Map([['items', 'V2']]), rows), []);
});

test('tracks materialized views and unlogged tables without reading SQL inside strings', (t) => {
  const dir = migrations(t, {
    'V1__first.sql': [
      'CREATE UNLOGGED TABLE "stage" (id text);',
      'CREATE MATERIALIZED VIEW stale AS SELECT id FROM "stage";',
      'CREATE MATERIALIZED VIEW live AS SELECT id FROM "stage";',
      "COMMENT ON TABLE stage IS 'Example: CREATE TABLE ignored (id text);';",
      'DO $body$ BEGIN NULL; -- CREATE TABLE ignored_again (id text);',
      'END $body$;',
    ].join('\n'),
    'V2__later.sql': [
      'DROP MATERIALIZED VIEW PUBLIC.stale;',
      'ALTER MATERIALIZED VIEW live RENAME TO summary;',
    ].join('\n'),
  });
  assert.deepEqual(Object.fromEntries(migratedRelations(dir)), { stage: 'V1', summary: 'V1' });
});

test('reads tables a DO block creates, but not tables inside function bodies or EXECUTE strings', (t) => {
  const dir = migrations(t, {
    'V1__first.sql': [
      'DO $$',
      'BEGIN',
      '  CREATE TABLE workspace_modules (tenant_id text PRIMARY KEY); -- CREATE TABLE commented (id text);',
      "  EXECUTE 'CREATE TABLE dynamic_only (id text)';",
      'END $$;',
      'CREATE FUNCTION f() RETURNS void LANGUAGE plpgsql AS $fn$ BEGIN CREATE TABLE in_function (id text); END $fn$;',
      'do $x$ BEGIN DROP TABLE IF EXISTS workspace_modules; END $x$;',
      'DO LANGUAGE plpgsql $y$ BEGIN CREATE TABLE after_language (id text); END $y$;',
    ].join('\n'),
  });
  assert.deepEqual(Object.fromEntries(migratedRelations(dir)), { after_language: 'V1' });
});

test('reports unclassified, stale, duplicated and misdated rows', () => {
  const rows = registerRows(
    [row('items', 'V3'), row('items', 'V2'), row('dropped', 'V1')].join('\n'),
  );
  const problems = check(new Map([['items', 'V2'], ['lots', 'V5']]), rows);
  assert.deepEqual(problems, [
    'items (line 1): From is "V3" but V2 creates it.',
    'items is listed twice (lines 1 and 2).',
    'dropped (line 3) is not created by any migration, or a later migration drops it: remove the row.',
    'flyway_schema_history (created by Flyway) is not listed.',
    'lots (created by V5) is not classified: add a row to docs/database/TABLE_CLASSES.md.',
  ]);
});

test('the committed register classifies every migrated table', () => {
  const problems = check(migratedRelations(), registerRows(readFileSync(REGISTER, 'utf8')));
  assert.deepEqual(problems, []);
});
