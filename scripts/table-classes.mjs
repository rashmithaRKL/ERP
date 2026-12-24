// MB-1a: every table and view the Flyway migrations create is classified exactly once in
// docs/database/TABLE_CLASSES.md, with the creating migration in its "From" column. MB-1c: once a migration creates
// app_current_tenant() (V120), every tenant-owned row is `enforced`, and a tenant-owned table created after V120 has its
// own ENABLE, FORCE and tenant_isolation statements. A static check (no database), run in CI before the API tests;
// TableClassificationTest checks the same register against the migrated catalogue.
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
export const MIGRATIONS = join(root, 'services/erp-api/src/main/resources/db/migration');
export const REGISTER = join(root, 'docs/database/TABLE_CLASSES.md');
const COLUMNS = 10;
const CLASS = 1;
const RLS = 4;
const FROM = 8;

const name = String.raw`(?:"?public"?\.)?"?([a-z_][a-z0-9_]*)"?`;
const relation = String.raw`(?:table|(?:materialized\s+)?view)`;
const statements = [
  ['create', new RegExp(String.raw`\bcreate\s+(?:unlogged\s+)?table\s+(?:if\s+not\s+exists\s+)?${name}`, 'gi')],
  ['create', new RegExp(String.raw`\bcreate\s+(?:or\s+replace\s+)?(?:materialized\s+)?view\s+(?:if\s+not\s+exists\s+)?${name}`, 'gi')],
  ['rename', new RegExp(String.raw`\balter\s+${relation}\s+(?:if\s+exists\s+)?(?:only\s+)?${name}\s+rename\s+to\s+${name}`, 'gi')],
  ['drop', new RegExp(String.raw`\bdrop\s+${relation}\s+(?:if\s+exists\s+)?([a-z0-9_",.\s]+?)\s*(?:cascade|restrict)?\s*;`, 'gi')],
];

function relationSql(sql) {
  // Literal strings and function bodies can contain example SQL. Keep quoted relation names, and read the body of a
  // DO block, which runs once like the rest of the migration (V113 creates workspace_modules inside one).
  return sql.replace(
    /"(?:[^"]|"")*"|--[^\n]*|\/\*[\s\S]*?\*\/|\bE'(?:[^'\\]|\\[\s\S]|'')*'|'(?:[^']|'')*'|(\$(?:[a-z_][a-z0-9_]*)?\$)[\s\S]*?\1/gi,
    (token, tag, at, whole) => {
      if (token.startsWith('"')) return token;
      if (tag && /\bdo(?:\s+language\s+[a-z_]+)?\s*$/i.test(whole.slice(Math.max(0, at - 40), at)))
        return ` ${relationSql(token.slice(tag.length, -tag.length))} `;
      return ' ';
    },
  );
}

function migrationFiles(dir) {
  return readdirSync(dir)
    .map((file) => ({ file, match: /^V(\d+)__.+\.sql$/.exec(file) }))
    .filter(({ match }) => match)
    .sort((a, b) => Number(a.match[1]) - Number(b.match[1]));
}

/**
 * MB-1c: the row-level security the migrations in `dir` set up. `version` is the migration that creates
 * app_current_tenant() (null before MB-1c); `tables` holds every table with all three of its own `ALTER TABLE … ENABLE
 * ROW LEVEL SECURITY`, `ALTER TABLE … FORCE ROW LEVEL SECURITY` and `CREATE POLICY tenant_isolation ON …` statements.
 */
export function rowLevelSecurity(dir = MIGRATIONS) {
  let version = null;
  const seen = { enable: new Set(), force: new Set(), policy: new Set() };
  const table = String.raw`(?:only\s+)?${name}`;
  const patterns = [
    ['enable', new RegExp(String.raw`\balter\s+table\s+(?:if\s+exists\s+)?${table}\s+enable\s+row\s+level\s+security`, 'gi')],
    ['force', new RegExp(String.raw`\balter\s+table\s+(?:if\s+exists\s+)?${table}\s+force\s+row\s+level\s+security`, 'gi')],
    ['policy', new RegExp(String.raw`\bcreate\s+policy\s+"?tenant_isolation"?\s+on\s+${table}`, 'gi')],
  ];
  for (const { file, match } of migrationFiles(dir)) {
    const sql = relationSql(readFileSync(join(dir, file), 'utf8'));
    if (!version && /\bcreate\s+(?:or\s+replace\s+)?function\s+(?:"?public"?\.)?app_current_tenant\s*\(/i.test(sql))
      version = `V${match[1]}`;
    for (const [kind, pattern] of patterns) for (const m of sql.matchAll(pattern)) seen[kind].add(m[1].toLowerCase());
  }
  const tables = new Set([...seen.enable].filter((t) => seen.force.has(t) && seen.policy.has(t)));
  return { version, tables };
}

/** Tables and views alive after every migration in `dir`, mapped to the version that created them ("V12"). */
export function migratedRelations(dir = MIGRATIONS) {
  const files = migrationFiles(dir);
  const alive = new Map();
  for (const { file, match } of files) {
    const version = `V${match[1]}`;
    const sql = relationSql(readFileSync(join(dir, file), 'utf8'));
    const events = [];
    for (const [kind, pattern] of statements)
      for (const m of sql.matchAll(pattern)) events.push({ at: m.index, kind, m });
    events.sort((a, b) => a.at - b.at);
    for (const { kind, m } of events) {
      if (kind === 'create') {
        const table = m[1].toLowerCase();
        if (!alive.has(table)) alive.set(table, version);
      } else if (kind === 'rename') {
        const from = m[1].toLowerCase();
        if (alive.has(from)) {
          alive.set(m[2].toLowerCase(), alive.get(from));
          alive.delete(from);
        }
      } else {
        for (const part of m[1].split(','))
          alive.delete(part.trim().replace(/"/g, '').toLowerCase().replace(/^public\./, ''));
      }
    }
  }
  return alive;
}

/** The register's classification rows: a 10-cell table row whose first cell is a backticked name. */
export function registerRows(text) {
  const rows = [];
  text.split('\n').forEach((line, index) => {
    if (!line.startsWith('| `')) return;
    const cells = line.trim().replace(/^\|/, '').replace(/\|$/, '').split('|').map((c) => c.trim());
    if (cells.length !== COLUMNS) return;
    rows.push({
      line: index + 1,
      table: cells[0].replace(/`/g, ''),
      cls: cells[CLASS],
      kind: cells[2],
      rls: cells[RLS],
      tenant: cells[3],
      from: cells[FROM],
    });
  });
  return rows;
}

/** Every disagreement between the migrations and the register, as readable sentences (empty when they agree). */
export function check(relations, rows, security = { version: null, tables: new Set() }) {
  const problems = [];
  const seen = new Map();
  for (const row of rows) {
    if (seen.has(row.table))
      problems.push(`${row.table} is listed twice (lines ${seen.get(row.table)} and ${row.line}).`);
    seen.set(row.table, row.line);
    if (row.table === 'flyway_schema_history') {
      if (row.from !== 'Flyway') problems.push(`flyway_schema_history: From must be "Flyway", not "${row.from}".`);
    } else if (!relations.has(row.table)) {
      problems.push(
        `${row.table} (line ${row.line}) is not created by any migration, or a later migration drops it: remove the row.`,
      );
    } else if (row.from !== relations.get(row.table)) {
      problems.push(
        `${row.table} (line ${row.line}): From is "${row.from}" but ${relations.get(row.table)} creates it.`,
      );
    }
  }
  if (!seen.has('flyway_schema_history')) problems.push('flyway_schema_history (created by Flyway) is not listed.');
  if (security.version) {
    const since = Number(security.version.slice(1));
    for (const row of rows) {
      if (row.cls !== 'tenant-owned') continue;
      if (row.rls !== 'enforced')
        problems.push(
          `${row.table} (line ${row.line}): RLS is "${row.rls}" but ${security.version} enforces row-level security on every tenant-owned table: use "enforced".`,
        );
      const created = relations.get(row.table);
      const ownTable = row.kind !== 'view' && row.tenant === '`tenant_id`';
      if (created && Number(created.slice(1)) > since && ownTable && !security.tables.has(row.table))
        problems.push(
          `${row.table} (line ${row.line}) is tenant-owned and created after ${security.version}: its migration must ENABLE and FORCE ROW LEVEL SECURITY and CREATE POLICY tenant_isolation (docs/security/RLS.md).`,
        );
    }
  }
  for (const [table, version] of relations)
    if (!seen.has(table))
      problems.push(`${table} (created by ${version}) is not classified: add a row to docs/database/TABLE_CLASSES.md.`);
  return problems;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  const relations = migratedRelations();
  const rows = registerRows(readFileSync(REGISTER, 'utf8'));
  const problems = check(relations, rows, rowLevelSecurity());
  if (problems.length) {
    console.error(`docs/database/TABLE_CLASSES.md disagrees with the migrations (${problems.length}):`);
    for (const problem of problems) console.error(`- ${problem}`);
    console.error('See "Database table classification" in services/erp-api/README.md.');
    process.exit(1);
  }
  console.log(`Table classification OK: ${rows.length} rows, ${relations.size} migrated tables and views.`);
}
