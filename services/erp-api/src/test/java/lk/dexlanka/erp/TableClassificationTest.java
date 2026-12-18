package lk.dexlanka.erp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * MB-1a: every table and view the migrations create is classified in {@code docs/database/table-classes.json}, and the
 * register matches the schema. A private schema is migrated from empty with every migration, then compared with the
 * register. The test fails when
 *
 * <ul>
 *   <li>a table or view exists that the register does not list;
 *   <li>the register lists a table or view that no migration creates (unless it is marked {@code pendingMerge});
 *   <li>a tenant-owned table has no {@code tenant_id}, or a nullable one without a recorded reason;
 *   <li>a platform-owned, global, system or tenant-child table has a {@code tenant_id} column without a recorded reason;
 *   <li>a recorded fact (tenant_id NOT NULL, indexed, part of a composite FK; tenant-child parent FK; view base tables
 *       and {@code security_invoker}) no longer matches the schema.
 * </ul>
 *
 * MB-1c builds row-level security from this register, so a table missing here would silently stay without a policy.
 */
class TableClassificationTest extends IntegrationTestBase {
    static final Path REGISTER = Path.of("../../docs/database/table-classes.json");
    private static final String FILE = "docs/database/table-classes.json";
    private static final Set<String> CATEGORIES =
            Set.of("tenant-owned", "tenant-child", "platform-owned", "global", "system");

    /** What the migrated schema says about one table. */
    record TableFacts(
            boolean hasTenantId,
            boolean tenantIdNotNull,
            boolean tenantIdIndexed,
            boolean tenantCompositeFk,
            Set<String> foreignKeys) {}

    record ViewFacts(boolean securityInvoker, Set<String> baseTables) {}

    @Test
    void everyTableIsClassifiedAndTheRegisterMatchesTheSchema() throws Exception {
        JsonNode register = new ObjectMapper().readTree(Files.readString(REGISTER));
        String schema = "mb1a_" + id().replace("-", "");
        try {
            Flyway.configure()
                    .dataSource(s.db().getDataSource())
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            var failures = new ArrayList<String>();
            checkTables(register.path("tables"), tables(schema), failures);
            checkViews(register.path("views"), views(schema), failures);
            assertThat(failures)
                    .as(
                            "%d problem(s) with the table classification register %s (MB-1a):%n- %s%n",
                            failures.size(), FILE, String.join("\n- ", failures))
                    .isEmpty();
        } finally {
            s.db().execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    /** Each failure mode fires, with a message naming the table and the fix (synthetic register and schema). */
    @Test
    void theCheckReportsEveryKindOfDrift() throws Exception {
        JsonNode register = new ObjectMapper().readTree("""
                {"tables": {
                  "orders":   {"category": "tenant-owned", "tenantIdNotNull": true, "tenantIdIndexed": true, "tenantCompositeFk": false},
                  "notes":    {"category": "tenant-owned", "tenantIdNotNull": false, "tenantIdIndexed": true, "tenantCompositeFk": true},
                  "plans":    {"category": "platform-owned", "justification": "shared catalogue"},
                  "runs":     {"category": "tenant-child", "parent": ["job_id -> jobs(id)"], "recommendation": "add tenant_id"},
                  "dropped":  {"category": "system", "justification": "x", "readers": "y"},
                  "upcoming": {"category": "tenant-owned", "pendingMerge": "V200 (branch x)"}
                }}""");
        var actual = new TreeMap<String, TableFacts>();
        actual.put("orders", new TableFacts(true, true, true, true, Set.of()));
        actual.put("notes", new TableFacts(true, false, true, true, Set.of()));
        actual.put("plans", new TableFacts(true, true, false, false, Set.of()));
        actual.put("runs", new TableFacts(false, false, false, false, Set.of("event_id -> events(id)")));
        actual.put("newcomer", new TableFacts(true, true, true, false, Set.of()));
        var failures = new ArrayList<String>();
        checkTables(register.path("tables"), actual, failures);
        assertThat(failures)
                .anySatisfy(f ->
                        assertThat(f).startsWith("newcomer is not classified").contains("\"tenant-owned\""))
                .anySatisfy(f -> assertThat(f).startsWith("dropped is in").contains("pendingMerge"))
                .anySatisfy(f -> assertThat(f).startsWith("notes.tenant_id is nullable"))
                .anySatisfy(f -> assertThat(f).startsWith("plans is classified platform-owned but has a tenant_id"))
                .anySatisfy(f -> assertThat(f).startsWith("orders: \"tenantCompositeFk\" is recorded as false"))
                .anySatisfy(f -> assertThat(f).startsWith("runs: parent FK \"job_id -> jobs(id)\" does not exist"))
                .noneSatisfy(f -> assertThat(f).contains("upcoming"))
                .hasSize(6);

        JsonNode views = new ObjectMapper().readTree("""
                {"old_view": {"baseTables": ["a"], "securityInvoker": false},
                 "kept":     {"baseTables": ["a"], "securityInvoker": true}}""");
        var viewFailures = new ArrayList<String>();
        checkViews(
                views,
                Map.of(
                        "kept",
                        new ViewFacts(false, new TreeSet<>(Set.of("a", "b"))),
                        "new_view",
                        new ViewFacts(false, new TreeSet<>(Set.of("a")))),
                viewFailures);
        assertThat(viewFailures)
                .anySatisfy(f -> assertThat(f).startsWith("view new_view is not classified"))
                .anySatisfy(f -> assertThat(f).startsWith("view old_view is in"))
                .anySatisfy(f -> assertThat(f).startsWith("view kept: \"securityInvoker\" is recorded as true"))
                .anySatisfy(f -> assertThat(f).startsWith("view kept: \"baseTables\""))
                .hasSize(4);
    }

    // ------------------------------------------------------------------ checks

    static void checkTables(JsonNode registered, Map<String, TableFacts> actual, List<String> failures) {
        for (var entry : actual.entrySet()) {
            String table = entry.getKey();
            TableFacts facts = entry.getValue();
            JsonNode e = registered.get(table);
            if (e == null) {
                failures.add(unclassified(table, facts));
                continue;
            }
            String category = e.path("category").asText();
            if (!CATEGORIES.contains(category)) {
                failures.add("%s: unknown category \"%s\"; use one of %s"
                        .formatted(table, category, new TreeSet<>(CATEGORIES)));
                continue;
            }
            if (category.equals("tenant-owned")) checkTenantOwned(table, e, facts, failures);
            else checkWithoutTenant(table, category, e, facts, failures);
        }
        for (var names = registered.fieldNames(); names.hasNext(); ) {
            String table = names.next();
            if (actual.containsKey(table) || registered.get(table).hasNonNull("pendingMerge")) continue;
            failures.add(("%s is in %s but no migration creates it. If the table was dropped or renamed, remove or "
                            + "rename its entry; if it comes from a branch not yet on main, add \"pendingMerge\": "
                            + "\"V<n> (branch <name>)\" to its entry.")
                    .formatted(table, FILE));
        }
    }

    private static void checkTenantOwned(String table, JsonNode e, TableFacts facts, List<String> failures) {
        if (!facts.hasTenantId()) {
            failures.add(("%s is classified tenant-owned but has no tenant_id column. Add \"tenant_id text NOT NULL "
                            + "REFERENCES tenants(id)\" in a new migration, or reclassify it (tenant-child with its "
                            + "parent FK, platform-owned, global or system) with a justification.")
                    .formatted(table));
            return;
        }
        String reason = e.path("tenantIdNullableReason").asText("").strip();
        if (!facts.tenantIdNotNull() && reason.isEmpty())
            failures.add(("%s.tenant_id is nullable. A tenant-owned table needs tenant_id NOT NULL (write a forward "
                            + "migration), or record why rows without a workspace exist in \"tenantIdNullableReason\" "
                            + "(MB-1c then needs a policy for those rows).")
                    .formatted(table));
        if (facts.tenantIdNotNull() && !reason.isEmpty())
            failures.add(
                    "%s.tenant_id is NOT NULL now; remove \"tenantIdNullableReason\" from its entry.".formatted(table));
        fact(table, e, "tenantIdNotNull", facts.tenantIdNotNull(), failures);
        fact(table, e, "tenantIdIndexed", facts.tenantIdIndexed(), failures);
        fact(table, e, "tenantCompositeFk", facts.tenantCompositeFk(), failures);
    }

    private static void checkWithoutTenant(
            String table, String category, JsonNode e, TableFacts facts, List<String> failures) {
        if (facts.hasTenantId()) {
            if (category.equals("tenant-child"))
                failures.add(("%s now has a tenant_id column: reclassify it as \"tenant-owned\" (with "
                                + "tenantIdNotNull, tenantIdIndexed, tenantCompositeFk) and drop \"parent\".")
                        .formatted(table));
            else if (e.path("tenantColumnReason").asText("").isBlank())
                failures.add(("%s is classified %s but has a tenant_id column. Reclassify it as \"tenant-owned\" so "
                                + "MB-1c gives it row-level security, or record in \"tenantColumnReason\" why a "
                                + "%s table carries a workspace id.")
                        .formatted(table, category, category));
        }
        switch (category) {
            case "tenant-child" -> {
                JsonNode parents = e.path("parent");
                if (!parents.isArray() || parents.isEmpty())
                    failures.add("%s is tenant-child but lists no \"parent\" FK (format \"col -> parent_table(col)\")."
                            .formatted(table));
                for (JsonNode parent : parents)
                    if (!facts.foreignKeys().contains(parent.asText()))
                        failures.add("%s: parent FK \"%s\" does not exist; its FKs are %s. Fix \"parent\"."
                                .formatted(table, parent.asText(), facts.foreignKeys()));
                if (e.path("recommendation").asText("").isBlank())
                    failures.add(
                            "%s is tenant-child: add a \"recommendation\" for MB-1c (add tenant_id, or how it is read)."
                                    .formatted(table));
            }
            case "system" -> {
                if (e.path("justification").asText("").isBlank()
                        || e.path("readers").asText("").isBlank())
                    failures.add("%s is system: give a \"justification\" and \"readers\" (which role may read it)."
                            .formatted(table));
            }
            default -> {
                if (e.path("justification").asText("").isBlank())
                    failures.add("%s is %s: give a \"justification\" (why it is shared, not workspace data)."
                            .formatted(table, category));
            }
        }
    }

    private static void fact(String table, JsonNode e, String field, boolean actual, List<String> failures) {
        JsonNode recorded = e.get(field);
        if (recorded == null || !recorded.isBoolean())
            failures.add("%s: add \"%s\": %s to its entry.".formatted(table, field, actual));
        else if (recorded.asBoolean() != actual)
            failures.add(
                    "%s: \"%s\" is recorded as %s but the schema says %s; update the entry (and the MB-1c risk list in docs/database/TABLE_CLASSES.md)."
                            .formatted(table, field, recorded.asBoolean(), actual));
    }

    private static String unclassified(String table, TableFacts facts) {
        if (facts.hasTenantId())
            return ("%s is not classified. Add to \"tables\" in %s: \"%s\": {\"category\": \"tenant-owned\", "
                            + "\"createdIn\": \"V<n>\", \"tenantIdNotNull\": %s, \"tenantIdIndexed\": %s, "
                            + "\"tenantCompositeFk\": %s} and count it in docs/database/TABLE_CLASSES.md.")
                    .formatted(
                            table,
                            FILE,
                            table,
                            facts.tenantIdNotNull(),
                            facts.tenantIdIndexed(),
                            facts.tenantCompositeFk());
        return ("%s is not classified and has no tenant_id. Prefer adding tenant_id text NOT NULL (tenant-owned). "
                        + "Otherwise add to \"tables\" in %s one of: {\"category\": \"tenant-child\", \"createdIn\": "
                        + "\"V<n>\", \"parent\": [\"<col> -> <parent_table>(<col>)\"], \"recommendation\": \"...\"} "
                        + "(its FKs: %s) · {\"category\": \"platform-owned\" or \"global\", \"justification\": \"...\"} · "
                        + "{\"category\": \"system\", \"justification\": \"...\", \"readers\": \"...\"}.")
                .formatted(table, FILE, facts.foreignKeys());
    }

    static void checkViews(JsonNode registered, Map<String, ViewFacts> actual, List<String> failures) {
        for (var entry : actual.entrySet()) {
            String view = entry.getKey();
            ViewFacts facts = entry.getValue();
            JsonNode e = registered.get(view);
            if (e == null) {
                failures.add(("view %s is not classified. Add to \"views\" in %s: \"%s\": {\"createdIn\": \"V<n>\", "
                                + "\"baseTables\": %s, \"securityInvoker\": %s} (MB-1c: views must use "
                                + "security_invoker = true).")
                        .formatted(view, FILE, view, json(facts.baseTables()), facts.securityInvoker()));
                continue;
            }
            fact("view " + view, e, "securityInvoker", facts.securityInvoker(), failures);
            var recorded = new TreeSet<String>();
            e.path("baseTables").forEach(t -> recorded.add(t.asText()));
            if (!recorded.equals(facts.baseTables()))
                failures.add("view %s: \"baseTables\" is %s but the view reads %s; update its entry."
                        .formatted(view, json(recorded), json(facts.baseTables())));
        }
        for (var names = registered.fieldNames(); names.hasNext(); ) {
            String view = names.next();
            if (!actual.containsKey(view) && !registered.get(view).hasNonNull("pendingMerge"))
                failures.add("view %s is in %s but no migration creates it; remove its entry.".formatted(view, FILE));
        }
    }

    private static String json(Set<String> names) {
        return names.stream().map(n -> "\"" + n + "\"").toList().toString();
    }

    // ------------------------------------------------------------------ schema facts

    private Map<String, TableFacts> tables(String schema) {
        var tenantColumn = new HashMap<String, Boolean>();
        s.db().query(
                        """
                SELECT c.relname, a.attnotnull FROM pg_class c
                JOIN pg_namespace n ON n.oid=c.relnamespace
                LEFT JOIN pg_attribute a ON a.attrelid=c.oid AND a.attname='tenant_id' AND NOT a.attisdropped
                WHERE n.nspname=? AND c.relkind IN ('r','p')""",
                        rs -> {
                            tenantColumn.put(rs.getString(1), rs.getObject(2) == null ? null : rs.getBoolean(2));
                        },
                        schema);
        var indexed = new TreeSet<>(s.db().queryForList("""
                SELECT DISTINCT c.relname FROM pg_index i
                JOIN pg_class c ON c.oid=i.indrelid JOIN pg_namespace n ON n.oid=c.relnamespace
                JOIN pg_attribute a ON a.attrelid=c.oid AND a.attnum=i.indkey[0]
                WHERE n.nspname=? AND a.attname='tenant_id'""", String.class, schema));
        var foreignKeys = new HashMap<String, Set<String>>();
        var composite = new TreeSet<String>();
        s.db().query(
                        """
                SELECT c.relname,
                       (SELECT string_agg(a.attname, ', ' ORDER BY k.ord) FROM unnest(f.conkey) WITH ORDINALITY k(n, ord)
                          JOIN pg_attribute a ON a.attrelid=f.conrelid AND a.attnum=k.n) AS cols,
                       p.relname AS parent,
                       (SELECT string_agg(a.attname, ', ' ORDER BY k.ord) FROM unnest(f.confkey) WITH ORDINALITY k(n, ord)
                          JOIN pg_attribute a ON a.attrelid=f.confrelid AND a.attnum=k.n) AS parent_cols
                FROM pg_constraint f
                JOIN pg_class c ON c.oid=f.conrelid JOIN pg_namespace n ON n.oid=c.relnamespace
                JOIN pg_class p ON p.oid=f.confrelid
                WHERE n.nspname=? AND f.contype='f'""",
                        rs -> {
                            String cols = rs.getString("cols");
                            foreignKeys
                                    .computeIfAbsent(rs.getString("relname"), k -> new TreeSet<>())
                                    .add(cols + " -> " + rs.getString("parent") + "(" + rs.getString("parent_cols")
                                            + ")");
                            var colList = List.of(cols.split(", "));
                            if (colList.size() > 1 && colList.contains("tenant_id"))
                                composite.add(rs.getString("relname"));
                        },
                        schema);
        var out = new TreeMap<String, TableFacts>();
        tenantColumn.forEach((table, notNull) -> out.put(
                table,
                new TableFacts(
                        notNull != null,
                        Boolean.TRUE.equals(notNull),
                        indexed.contains(table),
                        composite.contains(table),
                        foreignKeys.getOrDefault(table, Set.of()))));
        return out;
    }

    private Map<String, ViewFacts> views(String schema) {
        var out = new TreeMap<String, ViewFacts>();
        s.db().query(
                        """
                SELECT c.relname,
                       COALESCE(c.reloptions::text[] && ARRAY['security_invoker=true','security_invoker=on',
                                                               'security_invoker=1'], false) AS invoker
                FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname=? AND c.relkind IN ('v','m')""",
                        rs -> {
                            out.put(rs.getString(1), new ViewFacts(rs.getBoolean(2), new TreeSet<>()));
                        },
                        schema);
        s.db().query(
                        """
                SELECT DISTINCT v.relname AS view, t.relname AS base
                FROM pg_class v JOIN pg_namespace n ON n.oid=v.relnamespace
                JOIN pg_rewrite r ON r.ev_class=v.oid
                JOIN pg_depend d ON d.objid=r.oid AND d.classid='pg_rewrite'::regclass
                                 AND d.refclassid='pg_class'::regclass
                JOIN pg_class t ON t.oid=d.refobjid
                WHERE n.nspname=? AND v.relkind IN ('v','m') AND t.oid<>v.oid AND t.relkind IN ('r','p','v','m')""",
                        rs -> {
                            out.get(rs.getString("view")).baseTables().add(rs.getString("base"));
                        },
                        schema);
        return out;
    }
}
