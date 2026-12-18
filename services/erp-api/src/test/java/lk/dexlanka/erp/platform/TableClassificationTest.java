package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/**
 * MB-1a: every table and view in the migrated schema is classified exactly once in
 * {@code docs/database/TABLE_CLASSES.md}, and the register's catalogue facts (tenant column, RLS expectation, history
 * guards) match {@code pg_catalog}. A new migration that creates a table fails here until its row is added; a dropped
 * table fails until its row is removed. {@code scripts/table-classes.mjs} is the fast static twin of this check (CI
 * runs it before the API tests).
 */
class TableClassificationTest extends IntegrationTestBase {
    static final Path REGISTER = Path.of("../../docs/database/TABLE_CLASSES.md");

    static final Set<String> CLASSES = Set.of("tenant-owned", "platform-owned", "global");
    static final Set<String> KINDS =
            Set.of("business", "history", "reference", "security", "operational", "platform", "view");
    static final Set<String> RLS = Set.of("required", "invoker", "no");
    static final Set<String> PERSONAL = Set.of("yes", "no");
    static final Set<String> RETENTION =
            Set.of("financial", "audit", "hr", "workspace", "secret", "transient", "platform");
    static final List<String> GUARDS = List.of("truncate", "immutable", "guarded");

    /** tgtype bits: ROW 1, BEFORE 2, DELETE 8, UPDATE 16; 34 = BEFORE statement-level TRUNCATE (V85/V98). */
    static final int ROW = 1, BEFORE = 2, DELETE = 8, UPDATE = 16, BEFORE_TRUNCATE_STATEMENT = 34;

    private static final Pattern VIA = Pattern.compile("via `([a-z_][a-z0-9_]*)`");
    private static final Pattern FROM = Pattern.compile("V\\d+|Flyway");

    record Entry(
            int line,
            String table,
            String cls,
            String kind,
            String tenant,
            String rls,
            String guards,
            String personal,
            String retention,
            String from,
            String notes) {}

    record Relation(String name, boolean view, boolean hasTenant, boolean tenantNotNull) {}

    @Test
    void everyTableAndViewIsClassifiedOnceAndMatchesTheCatalogue() throws IOException {
        var register = register();
        var relations = relations();
        var guards = guards();
        var parents = foreignKeyParents();
        List<String> problems = new ArrayList<>();

        var byName = new LinkedHashMap<String, Entry>();
        for (var e : register) {
            var earlier = byName.putIfAbsent(e.table(), e);
            if (earlier != null)
                problems.add("%s is listed twice (lines %d and %d)".formatted(e.table(), earlier.line(), e.line()));
        }
        for (var r : relations.values())
            if (!byName.containsKey(r.name()))
                problems.add(r.name() + " exists in the schema but is not classified in TABLE_CLASSES.md");
        for (var e : byName.values())
            if (!relations.containsKey(e.table()))
                problems.add(
                        "%s (line %d) is classified but no longer exists in the schema".formatted(e.table(), e.line()));

        for (var e : byName.values()) {
            String at = "%s (line %d): ".formatted(e.table(), e.line());
            vocabulary(problems, at, "Class", e.cls(), CLASSES);
            vocabulary(problems, at, "Kind", e.kind(), KINDS);
            vocabulary(problems, at, "RLS", e.rls(), RLS);
            vocabulary(problems, at, "Personal data", e.personal(), PERSONAL);
            vocabulary(problems, at, "Retention", e.retention(), RETENTION);
            if (!FROM.matcher(e.from()).matches()) problems.add(at + "From must be V<N> or Flyway: " + e.from());
            if (e.personal().equals("yes") && !e.notes().contains("Personal:"))
                problems.add(at + "personal data yes needs a 'Personal: …' note naming the data");

            var r = relations.get(e.table());
            if (r == null) continue;
            if (e.kind().equals("view") != r.view())
                problems.add(at + (r.view() ? "is a view: Kind must be view" : "is a table: Kind cannot be view"));

            boolean tenantOwned = e.cls().equals("tenant-owned");
            String expectedTenant =
                    !r.hasTenant() ? null : r.view() || r.tenantNotNull() ? "`tenant_id`" : "`tenant_id` (nullable)";
            if (expectedTenant != null) {
                if (!e.tenant().equals(expectedTenant))
                    problems.add(at + "Tenant column must be " + expectedTenant + ", not " + e.tenant());
                if (!tenantOwned) problems.add(at + "has tenant_id, so Class must be tenant-owned");
            } else if (e.tenant().equals("—")) {
                if (tenantOwned) problems.add(at + "tenant-owned needs tenant_id or 'via `parent`'");
            } else {
                var via = VIA.matcher(e.tenant());
                if (!via.matches()) {
                    problems.add(at + "has no tenant_id: Tenant column must be — or via `parent`, not " + e.tenant());
                } else {
                    String parent = via.group(1);
                    var parentRelation = relations.get(parent);
                    if (!parents.getOrDefault(e.table(), Set.of()).contains(parent))
                        problems.add(at + "has no foreign key to " + parent);
                    else if (parentRelation == null || !parentRelation.hasTenant())
                        problems.add(at + parent + " has no tenant_id to inherit");
                    if (!tenantOwned) problems.add(at + "a 'via' tenant column means Class tenant-owned");
                }
            }

            String expectedRls = !tenantOwned ? "no" : r.view() ? "invoker" : "required";
            if (!e.rls().equals(expectedRls))
                problems.add(at + "RLS must be " + expectedRls + " for a " + e.cls() + (r.view() ? " view" : " table"));

            String expectedGuards = String.join(", ", guards.getOrDefault(e.table(), new TreeSet<>()));
            if (expectedGuards.isEmpty()) expectedGuards = "—";
            if (!e.guards().equals(expectedGuards))
                problems.add(at + "Guards must be '" + expectedGuards + "' (pg_trigger), not '" + e.guards() + "'");
        }

        assertThat(register).as("rows parsed from %s", REGISTER).hasSizeGreaterThan(200);
        assertThat(problems)
                .as("TABLE_CLASSES.md disagrees with the migrated schema; see 'Database table classification' in"
                        + " services/erp-api/README.md")
                .isEmpty();
    }

    @Test
    void theParserReadsOnlyRegisterRows() {
        var rows = parse(List.of(
                "| Class | Meaning | Rule |",
                "| `tenant-owned` | Workspace data | three cells, a vocabulary row |",
                "| `items` | tenant-owned | reference | `tenant_id` | required | guarded | no | workspace | V1 | |"));
        assertThat(rows)
                .singleElement()
                .isEqualTo(new Entry(
                        3,
                        "items",
                        "tenant-owned",
                        "reference",
                        "`tenant_id`",
                        "required",
                        "guarded",
                        "no",
                        "workspace",
                        "V1",
                        ""));
    }

    private static void vocabulary(List<String> problems, String at, String column, String value, Set<String> allowed) {
        if (!allowed.contains(value))
            problems.add(at + column + " '" + value + "' is not one of " + new TreeSet<>(allowed));
    }

    static List<Entry> register() throws IOException {
        return parse(Files.readAllLines(REGISTER));
    }

    /** A register row is a 10-cell Markdown table row whose first cell is a backticked name. */
    static List<Entry> parse(List<String> lines) {
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (!line.startsWith("| `") || !line.endsWith("|")) continue;
            String[] cells = line.substring(1, line.length() - 1).split("\\|", -1);
            if (cells.length != 10) continue;
            for (int c = 0; c < cells.length; c++) cells[c] = cells[c].strip();
            entries.add(new Entry(
                    i + 1,
                    cells[0].replace("`", ""),
                    cells[1],
                    cells[2],
                    cells[3],
                    cells[4],
                    cells[5],
                    cells[6],
                    cells[7],
                    cells[8],
                    cells[9]));
        }
        return entries;
    }

    private Map<String, Relation> relations() {
        var out = new TreeMap<String, Relation>();
        for (var r : rows("""
                SELECT c.relname::text AS name, c.relkind IN ('v','m') AS view,
                       a.attname IS NOT NULL AS has_tenant, coalesce(a.attnotnull, false) AS tenant_not_null
                FROM pg_class c
                JOIN pg_namespace n ON n.oid=c.relnamespace
                LEFT JOIN pg_attribute a ON a.attrelid=c.oid AND a.attname='tenant_id' AND NOT a.attisdropped
                WHERE n.nspname=current_schema() AND c.relkind IN ('r','p','v','m')""")) {
            String name = (String) r.get("name");
            out.put(name, new Relation(name, (Boolean) r.get("view"), (Boolean) r.get("has_tenant"), (Boolean)
                    r.get("tenant_not_null")));
        }
        return out;
    }

    /** Guard tokens per table, in {@link #GUARDS} order. */
    private Map<String, Set<String>> guards() {
        Map<String, Set<String>> out = new HashMap<>();
        for (var t : rows("""
                SELECT c.relname::text AS name, p.proname::text AS function_name, t.tgtype::int AS type
                FROM pg_trigger t
                JOIN pg_class c ON c.oid=t.tgrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                JOIN pg_proc p ON p.oid=t.tgfoid
                WHERE n.nspname=current_schema() AND NOT t.tgisinternal AND t.tgenabled<>'D'""")) {
            String function = (String) t.get("function_name");
            int type = (Integer) t.get("type");
            boolean rowBeforeChange = (type & ROW) != 0 && (type & BEFORE) != 0 && (type & (UPDATE | DELETE)) != 0;
            String token = null;
            if (function.equals("reject_history_mutation") && type == BEFORE_TRUNCATE_STATEMENT) token = "truncate";
            else if (function.equals("reject_history_mutation") && rowBeforeChange) token = "immutable";
            else if ((function.startsWith("protect_") || function.startsWith("guard_")) && rowBeforeChange)
                token = "guarded";
            if (token != null)
                out.computeIfAbsent(
                                (String) t.get("name"),
                                k -> new TreeSet<>((a, b) -> GUARDS.indexOf(a) - GUARDS.indexOf(b)))
                        .add(token);
        }
        return out;
    }

    private Map<String, Set<String>> foreignKeyParents() {
        Map<String, Set<String>> out = new HashMap<>();
        for (var k : rows("""
                SELECT c.relname::text AS child, f.relname::text AS parent
                FROM pg_constraint k
                JOIN pg_class c ON c.oid=k.conrelid
                JOIN pg_class f ON f.oid=k.confrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname=current_schema() AND k.contype='f'"""))
            out.computeIfAbsent((String) k.get("child"), x -> new HashSet<>()).add((String) k.get("parent"));
        return out;
    }
}
