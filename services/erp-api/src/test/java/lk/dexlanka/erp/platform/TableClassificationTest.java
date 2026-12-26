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
import java.util.function.Function;
import java.util.regex.Pattern;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/**
 * MB-1a: every table and view in the migrated schema is classified exactly once in
 * {@code docs/database/TABLE_CLASSES.md}, and the register's catalogue facts (tenant column, RLS state, history guards)
 * match {@code pg_catalog}. A new migration that creates a table fails here until its row is added; a dropped table
 * fails until its row is removed; a tenant-owned table without a tenant column, or with row-level security half on,
 * fails. {@code scripts/table-classes.mjs} is the fast static twin of the first two checks (CI runs it before the API
 * tests).
 */
class TableClassificationTest extends IntegrationTestBase {
    static final Path REGISTER = Path.of("../../docs/database/TABLE_CLASSES.md");

    static final Set<String> CLASSES = Set.of("tenant-owned", "platform-owned", "global");
    static final Set<String> KINDS =
            Set.of("business", "history", "reference", "security", "operational", "platform", "view");
    static final Set<String> RLS = Set.of("required", "invoker", "enforced", "no");
    static final Set<String> PERSONAL = Set.of("yes", "no");
    static final Set<String> RETENTION =
            Set.of("financial", "audit", "hr", "workspace", "secret", "transient", "platform");
    static final List<String> GUARDS = List.of("truncate", "immutable", "undeletable", "guarded");

    /** tgtype bits: ROW 1, BEFORE 2, DELETE 8, UPDATE 16; 34 = BEFORE statement-level TRUNCATE (V85/V98). */
    static final int ROW = 1, BEFORE = 2, DELETE = 8, UPDATE = 16, BEFORE_TRUNCATE_STATEMENT = 34;

    /**
     * Reviewed foreign keys from a relation that is not tenant-owned to a tenant-owned one. V42 tenants.first_admin_id:
     * the workspace row names its own first administrator, (id, first_admin_id) → users(tenant_id, id).
     */
    static final Map<String, Set<String>> REVIEWED_PLATFORM_REFERENCES = Map.of("tenants", Set.of("users"));

    /**
     * MB-1c, reviewed: tables whose owner may read (or, for security_events, insert workspace-less rows) through a
     * {@code platform_access} policy, which only V120's SECURITY DEFINER functions open (app.platform_access = on).
     * Value: the policy's command ({@code r} SELECT, {@code a} INSERT). See docs/security/RLS.md.
     */
    static final Map<String, String> PLATFORM_ACCESS = Map.ofEntries(
            Map.entry("users", "r"),
            Map.entry("account_activation_tokens", "r"),
            Map.entry("user_invitations", "r"),
            Map.entry("audit_events", "r"),
            Map.entry("workspace_modules", "r"),
            Map.entry("workspace_subscriptions", "r"),
            Map.entry("background_jobs", "r"),
            Map.entry("outbox_events", "r"),
            Map.entry("outbox_deliveries", "r"),
            Map.entry("pos_pickup_orders", "r"),
            Map.entry("licence_status", "r"),
            Map.entry("licences", "r"),
            // V127: read inside workspace_of_payment_link and workspace_of_payment_order only.
            Map.entry("payment_intents", "r"),
            // V131: read inside workspace_of_cake_portal and workspace_of_cake_request only.
            Map.entry("cake_portal_settings", "r"),
            Map.entry("cake_portal_requests", "r"),
            Map.entry("security_events", "a"));

    static final String PLATFORM_GATE = "(current_setting('app.platform_access'::text, true) = 'on'::text)";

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

    /**
     * rowSecurity/forceRowSecurity: pg_class.relrowsecurity/relforcerowsecurity; tenantPolicy: the table's only
     * permissive policy (besides a well-formed platform_access policy) is a FOR ALL policy named tenant_isolation, with
     * exactly section 5's expression (a table with its own tenant_id) or an EXISTS through the parent without OR (a
     * 'via' table), in USING and WITH CHECK; securityInvoker: a view created WITH (security_invoker = true);
     * platformAccess: the command of a well-formed platform_access policy (only the owner, only the gate), "?" for a
     * malformed one, null for none; ownerSubjectToRls: the owner is neither superuser nor BYPASSRLS.
     */
    record Relation(
            String name,
            boolean view,
            boolean materialized,
            boolean hasTenant,
            boolean tenantNotNull,
            boolean rowSecurity,
            boolean forceRowSecurity,
            boolean tenantPolicy,
            boolean securityInvoker,
            String platformAccess,
            boolean ownerSubjectToRls) {}

    /**
     * parents: foreign-key parents per table; sources: the relations each view reads; contextFunction: section 5's
     * app_current_tenant() exists, which MB-1c creates first, and from then on every tenant-owned table must be
     * enforced (plan section 5: a tenant-owned table without enabled and forced RLS fails CI); serverVersion:
     * server_version_num (security_invoker needs PostgreSQL 15).
     */
    record Catalogue(
            Map<String, Relation> relations,
            Map<String, Set<String>> guards,
            Map<String, Set<String>> parents,
            Map<String, Set<String>> sources,
            boolean contextFunction,
            int serverVersion) {}

    @Test
    void everyTableAndViewIsClassifiedOnceAndMatchesTheCatalogue() throws IOException {
        var register = register();
        var catalogue = catalogue(s.db()::queryForList);
        var problems = problems(register, catalogue, catalogue.contextFunction());

        assertThat(register).as("rows parsed from %s", REGISTER).hasSizeGreaterThan(200);
        assertThat(problems)
                .as("TABLE_CLASSES.md disagrees with the migrated schema; see 'Database table classification' in"
                        + " services/erp-api/README.md")
                .isEmpty();
    }

    /** The guard itself: probe tables in a rolled-back owner transaction, checked against the committed register. */
    @Test
    void failsOnUnclassifiedTablesAndTenantTablesThatAreNotReadyForRowLevelSecurity() throws IOException {
        var register = new ArrayList<>(register());
        register.addAll(parse(List.of(
                "| `probe_no_tenant` | tenant-owned | business | — | required | — | no | workspace | V1 | |",
                "| `probe_platform` | platform-owned | platform | — | no | — | no | platform | V1 | |",
                "| `probe_half_rls` | tenant-owned | business | `tenant_id` | required | — | no | workspace | V1 | |",
                "| `probe_unforced` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V1 | |",
                "| `probe_enforced` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V1 | |",
                "| `probe_leaky` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V1 | |",
                "| `probe_child` | global | reference | — | no | — | no | platform | V1 | |",
                "| `probe_required` | tenant-owned | business | `tenant_id` | required | — | no | workspace | V1 | |",
                "| `probe_opened` | tenant-owned | business | `tenant_id` | enforced | — | no | workspace | V1 | |")));
        List<List<String>> found = new ArrayList<>();
        asOwnerRolledBack(db -> {
            db.execute("CREATE TABLE probe_new (id text PRIMARY KEY, tenant_id text NOT NULL REFERENCES tenants(id))");
            db.execute("CREATE TABLE probe_no_tenant (id text PRIMARY KEY)");
            db.execute("CREATE TABLE probe_platform (id text PRIMARY KEY, tenant_id text)");
            db.execute("CREATE TABLE probe_half_rls (id text PRIMARY KEY, tenant_id text NOT NULL)");
            db.execute("ALTER TABLE probe_half_rls ENABLE ROW LEVEL SECURITY");
            db.execute("CREATE TABLE probe_unforced (id text PRIMARY KEY, tenant_id text NOT NULL)");
            db.execute("ALTER TABLE probe_unforced ENABLE ROW LEVEL SECURITY");
            db.execute("CREATE TABLE probe_enforced (id text PRIMARY KEY, tenant_id text NOT NULL)");
            db.execute("CREATE TABLE probe_leaky (id text PRIMARY KEY, tenant_id text NOT NULL)");
            // Section 5's function; CREATE OR REPLACE so the probe also runs once MB-1c has added it (rolled back).
            db.execute("""
                    CREATE OR REPLACE FUNCTION app_current_tenant() RETURNS text LANGUAGE sql STABLE PARALLEL SAFE
                    AS $$ SELECT NULLIF(btrim(current_setting('app.tenant_id', true)), '') $$""");
            for (var table : List.of("probe_unforced", "probe_enforced", "probe_leaky"))
                db.execute("CREATE POLICY tenant_isolation ON " + table
                        + " USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant())");
            db.execute("ALTER TABLE probe_enforced ENABLE ROW LEVEL SECURITY");
            db.execute("ALTER TABLE probe_enforced FORCE ROW LEVEL SECURITY");
            db.execute("CREATE POLICY open_door ON probe_leaky USING (true)");
            db.execute("ALTER TABLE probe_leaky ENABLE ROW LEVEL SECURITY");
            db.execute("ALTER TABLE probe_leaky FORCE ROW LEVEL SECURITY");
            db.execute("CREATE TABLE probe_child (id text PRIMARY KEY, item_tenant text, item_id text,"
                    + " FOREIGN KEY (item_tenant, item_id) REFERENCES items(tenant_id, id))");
            db.execute("CREATE TABLE probe_required (id text PRIMARY KEY, tenant_id text NOT NULL)");
            // MB-1c: a platform_access policy on a table outside the reviewed list.
            db.execute("CREATE TABLE probe_opened (id text PRIMARY KEY, tenant_id text NOT NULL)");
            db.execute("CREATE POLICY tenant_isolation ON probe_opened"
                    + " USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant())");
            db.execute("CREATE POLICY platform_access ON probe_opened FOR SELECT TO current_user"
                    + " USING (current_setting('app.platform_access', true) = 'on')");
            db.execute("ALTER TABLE probe_opened ENABLE ROW LEVEL SECURITY");
            db.execute("ALTER TABLE probe_opened FORCE ROW LEVEL SECURITY");
            var catalogue = catalogue(db::queryForList);
            found.add(problems(register, catalogue, false));
            found.add(problems(register, catalogue, true));
        });

        assertThat(found.get(0))
                .containsExactlyInAnyOrder(
                        "probe_new exists in the schema but is not classified in TABLE_CLASSES.md",
                        "probe_no_tenant (line %d): tenant-owned needs tenant_id or 'via `parent`'".formatted(1),
                        "probe_platform (line %d): Tenant column must be `tenant_id` (nullable), not —".formatted(2),
                        "probe_platform (line %d): has tenant_id, so Class must be tenant-owned".formatted(2),
                        ("probe_half_rls (line %d): row-level security is half on (enabled, not forced, no"
                                        + " tenant_isolation policy): finish it and mark RLS enforced")
                                .formatted(3),
                        ("probe_unforced (line %d): RLS enforced needs enabled and forced row-level security and the"
                                        + " tenant_isolation policy; missing: forced")
                                .formatted(4),
                        ("probe_leaky (line %d): RLS enforced needs enabled and forced row-level security and the"
                                        + " tenant_isolation policy; missing: tenant_isolation policy (the only"
                                        + " permissive policy, with section 5's expression)")
                                .formatted(6),
                        ("probe_child (line %d): has a foreign key to tenant-owned items, so it holds workspace data:"
                                        + " Class must be tenant-owned")
                                .formatted(7),
                        ("probe_opened (line %d): has a platform_access policy, but is not in the reviewed"
                                        + " PLATFORM_ACCESS list")
                                .formatted(9));
        assertThat(found.get(1))
                .contains(
                        "probe_required (line %d): tenant-owned table without enabled and forced row-level security (plan section 5)"
                                .formatted(8))
                .noneMatch(p -> p.startsWith("probe_enforced"))
                .noneMatch(p -> p.startsWith("items "));
    }

    static List<String> problems(List<Entry> register, Catalogue catalogue, boolean rlsOnEveryTenantTable) {
        var relations = catalogue.relations();
        var guards = catalogue.guards();
        var parents = catalogue.parents();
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
            if (!tenantOwned)
                for (var kind : List.of("foreign key to", "view over"))
                    for (var parent :
                            (kind.startsWith("f") ? parents : catalogue.sources()).getOrDefault(e.table(), Set.of())) {
                        var p = byName.get(parent);
                        if (p != null
                                && p.cls().equals("tenant-owned")
                                && !parent.equals(e.table())
                                && !REVIEWED_PLATFORM_REFERENCES
                                        .getOrDefault(e.table(), Set.of())
                                        .contains(parent))
                            problems.add(at + "has a " + kind + " tenant-owned " + parent
                                    + ", so it holds workspace data: Class must be tenant-owned");
                    }
            if (tenantOwned && r.materialized())
                problems.add(at + "a materialized view ignores row-level security: use a view or a table");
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

            rowLevelSecurity(problems, at, e, r, tenantOwned, rlsOnEveryTenantTable, catalogue);

            String expectedGuards = String.join(", ", guards.getOrDefault(e.table(), new TreeSet<>()));
            if (expectedGuards.isEmpty()) expectedGuards = "—";
            if (!e.guards().equals(expectedGuards))
                problems.add(at + "Guards must be '" + expectedGuards + "' (pg_trigger), not '" + e.guards() + "'");
        }
        return problems;
    }

    /**
     * RLS readiness. Not workspace data: {@code no}, and row-level security off. Tenant-owned: {@code enforced} once
     * the catalogue shows the section 5 state (table: enabled, forced, tenant_isolation policy; view:
     * security_invoker), otherwise {@code required} (table) or {@code invoker} (view) with nothing half done.
     */
    private static void rowLevelSecurity(
            List<String> problems,
            String at,
            Entry e,
            Relation r,
            boolean tenantOwned,
            boolean rlsOnEveryTenantTable,
            Catalogue catalogue) {
        String access = PLATFORM_ACCESS.get(e.table());
        if (r.platformAccess() != null && !r.platformAccess().equals(access))
            problems.add(at
                    + (access == null
                            ? "has a platform_access policy, but is not in the reviewed PLATFORM_ACCESS list"
                            : "platform_access policy must be command " + access
                                    + ", for the owner only, with the app.platform_access gate"));
        else if (access != null && r.platformAccess() == null && catalogue.contextFunction())
            problems.add(at + "the reviewed platform_access policy is missing");
        if (!tenantOwned) {
            if (!e.rls().equals("no")) problems.add(at + "RLS must be no for a " + e.cls() + " relation");
            if (r.rowSecurity() || r.tenantPolicy())
                problems.add(at + "row-level security is on, but a " + e.cls() + " table holds no workspace data");
            return;
        }
        if (r.view()) {
            // PostgreSQL 14 (the embedded cluster) has no security_invoker: a view then runs as its owner, which FORCE
            // subjects to the same policies, provided the owner does not bypass them and no source table has a
            // platform_access policy (which the owner could open).
            var leaky = new TreeSet<String>();
            for (var source : catalogue.sources().getOrDefault(e.table(), Set.of())) {
                var sourceRelation = catalogue.relations().get(source);
                if (sourceRelation != null && sourceRelation.platformAccess() != null) leaky.add(source);
            }
            if (!leaky.isEmpty())
                problems.add(at + "reads " + String.join(", ", leaky)
                        + ", which has a platform_access policy: a view must not read such a table");
            boolean invoker = r.securityInvoker()
                    || (catalogue.serverVersion() < 150000 && r.ownerSubjectToRls() && leaky.isEmpty());
            if (!Set.of("invoker", "enforced").contains(e.rls()))
                problems.add(at + "RLS must be invoker or enforced for a tenant-owned view");
            else if (rlsOnEveryTenantTable && !invoker)
                problems.add(at + "tenant-owned view without security_invoker (plan section 5)");
            else if (invoker != e.rls().equals("enforced") && (r.securityInvoker() || catalogue.contextFunction()))
                problems.add(at
                        + (invoker
                                ? "the view runs with security_invoker: mark RLS enforced"
                                : "RLS enforced needs the view to be re-created WITH (security_invoker = true)"));
            return;
        }
        boolean done = r.rowSecurity() && r.forceRowSecurity() && r.tenantPolicy();
        boolean started = r.rowSecurity() || r.forceRowSecurity() || r.tenantPolicy();
        List<String> missing = new ArrayList<>();
        if (!r.rowSecurity()) missing.add("enabled");
        if (!r.forceRowSecurity()) missing.add("forced");
        if (!r.tenantPolicy())
            missing.add("tenant_isolation policy (the only permissive policy, with section 5's expression)");
        switch (e.rls()) {
            case "enforced" -> {
                if (!done)
                    problems.add(at + "RLS enforced needs enabled and forced row-level security and the"
                            + " tenant_isolation policy; missing: " + String.join(", ", missing));
            }
            case "required" -> {
                if (done) problems.add(at + "row-level security is enforced: mark RLS enforced");
                else if (started)
                    problems.add(at + "row-level security is half on (" + (r.rowSecurity() ? "enabled" : "not enabled")
                            + ", " + (r.forceRowSecurity() ? "forced" : "not forced") + ", "
                            + (r.tenantPolicy() ? "tenant_isolation policy" : "no tenant_isolation policy")
                            + "): finish it and mark RLS enforced");
                else if (rlsOnEveryTenantTable)
                    problems.add(
                            at + "tenant-owned table without enabled and forced row-level security (plan section 5)");
            }
            default -> problems.add(at + "RLS must be required or enforced for a tenant-owned table");
        }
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

    static Catalogue catalogue(Function<String, List<Map<String, Object>>> rows) {
        boolean contextFunction = !rows.apply("""
                        SELECT 1 FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
                        WHERE n.nspname=current_schema() AND p.proname='app_current_tenant'""").isEmpty();
        int serverVersion = ((Number) rows.apply("SELECT current_setting('server_version_num')::integer AS v")
                        .getFirst()
                        .get("v"))
                .intValue();
        return new Catalogue(
                relations(rows),
                guards(rows),
                foreignKeyParents(rows),
                viewSources(rows),
                contextFunction,
                serverVersion);
    }

    private static Map<String, Relation> relations(Function<String, List<Map<String, Object>>> rows) {
        var out = new TreeMap<String, Relation>();
        for (var r : rows.apply("""
                SELECT c.relname::text AS name, c.relkind IN ('v','m') AS view, c.relkind = 'm' AS materialized,
                       a.attname IS NOT NULL AS has_tenant, coalesce(a.attnotnull, false) AS tenant_not_null,
                       c.relrowsecurity AS row_security, c.relforcerowsecurity AS force_row_security,
                       (SELECT count(*) FROM pg_policy p WHERE p.polrelid=c.oid AND p.polpermissive
                          AND p.polname<>'platform_access') = 1
                       AND EXISTS (
                           SELECT 1 FROM pg_policy p
                           CROSS JOIN LATERAL (SELECT pg_get_expr(p.polqual, p.polrelid) AS q,
                                                      coalesce(pg_get_expr(p.polwithcheck, p.polrelid),
                                                               pg_get_expr(p.polqual, p.polrelid)) AS w) e
                           WHERE p.polrelid=c.oid AND p.polname='tenant_isolation' AND p.polpermissive
                             AND p.polcmd='*'
                             AND CASE WHEN a.attname IS NOT NULL
                                 THEN e.q = '(tenant_id = app_current_tenant())'
                                      AND e.w = '(tenant_id = app_current_tenant())'
                                 ELSE e.q ~ '^\\(?EXISTS' AND e.q LIKE '%app_current_tenant()%' AND e.q !~* '\\mOR\\M'
                                      AND e.w ~ '^\\(?EXISTS' AND e.w LIKE '%app_current_tenant()%' AND e.w !~* '\\mOR\\M'
                                 END)
                         AS tenant_policy,
                       EXISTS (SELECT 1 FROM unnest(c.reloptions) o WHERE o ~* '^security_invoker=(true|on|yes|1)$')
                         AS security_invoker,
                       (SELECT CASE WHEN p.polpermissive AND p.polroles = ARRAY[c.relowner]::oid[]
                                     AND ((p.polcmd = 'r' AND pg_get_expr(p.polqual, p.polrelid) = '{GATE}'
                                           AND p.polwithcheck IS NULL)
                                          OR (p.polcmd = 'a' AND p.polqual IS NULL
                                              AND pg_get_expr(p.polwithcheck, p.polrelid)
                                                  = '((tenant_id IS NULL) AND {GATE})'))
                                    THEN p.polcmd::text ELSE '?' END
                        FROM pg_policy p WHERE p.polrelid=c.oid AND p.polname='platform_access') AS platform_access,
                       NOT (o.rolsuper OR o.rolbypassrls) AS owner_subject_to_rls
                FROM pg_class c
                JOIN pg_roles o ON o.oid=c.relowner
                JOIN pg_namespace n ON n.oid=c.relnamespace
                LEFT JOIN pg_attribute a ON a.attrelid=c.oid AND a.attname='tenant_id' AND NOT a.attisdropped
                WHERE n.nspname=current_schema() AND c.relkind IN ('r','p','v','m')""".replace("{GATE}", PLATFORM_GATE.replace("'", "''")))) {
            String name = (String) r.get("name");
            out.put(
                    name,
                    new Relation(
                            name,
                            (Boolean) r.get("view"),
                            (Boolean) r.get("materialized"),
                            (Boolean) r.get("has_tenant"),
                            (Boolean) r.get("tenant_not_null"),
                            (Boolean) r.get("row_security"),
                            (Boolean) r.get("force_row_security"),
                            (Boolean) r.get("tenant_policy"),
                            (Boolean) r.get("security_invoker"),
                            (String) r.get("platform_access"),
                            (Boolean) r.get("owner_subject_to_rls")));
        }
        return out;
    }

    /**
     * Guard tokens per table, in {@link #GUARDS} order. A reject_history_mutation() row trigger on UPDATE is
     * {@code immutable}; one on DELETE only is {@code undeletable} (V113 workspace_modules: rows change, never vanish).
     */
    private static Map<String, Set<String>> guards(Function<String, List<Map<String, Object>>> rows) {
        Map<String, Set<String>> out = new HashMap<>();
        Map<String, Integer> rejected = new HashMap<>();
        for (var t : rows.apply("""
                SELECT c.relname::text AS name, p.proname::text AS function_name, t.tgtype::int AS type
                FROM pg_trigger t
                JOIN pg_class c ON c.oid=t.tgrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                JOIN pg_proc p ON p.oid=t.tgfoid
                WHERE n.nspname=current_schema() AND NOT t.tgisinternal AND t.tgenabled<>'D'""")) {
            String function = (String) t.get("function_name");
            int type = (Integer) t.get("type");
            boolean rowBeforeChange = (type & ROW) != 0 && (type & BEFORE) != 0 && (type & (UPDATE | DELETE)) != 0;
            String name = (String) t.get("name");
            String token = null;
            if (function.equals("reject_history_mutation") && type == BEFORE_TRUNCATE_STATEMENT) token = "truncate";
            else if (function.equals("reject_history_mutation") && rowBeforeChange)
                rejected.merge(name, type & (UPDATE | DELETE), (a, b) -> a | b);
            else if ((function.startsWith("protect_") || function.startsWith("guard_")) && rowBeforeChange)
                token = "guarded";
            if (token != null) guardSet(out, name).add(token);
        }
        rejected.forEach(
                (name, events) -> guardSet(out, name).add((events & UPDATE) != 0 ? "immutable" : "undeletable"));
        return out;
    }

    private static Set<String> guardSet(Map<String, Set<String>> out, String table) {
        return out.computeIfAbsent(table, k -> new TreeSet<>((a, b) -> GUARDS.indexOf(a) - GUARDS.indexOf(b)));
    }

    private static Map<String, Set<String>> foreignKeyParents(Function<String, List<Map<String, Object>>> rows) {
        Map<String, Set<String>> out = new HashMap<>();
        for (var k : rows.apply("""
                SELECT c.relname::text AS child, f.relname::text AS parent
                FROM pg_constraint k
                JOIN pg_class c ON c.oid=k.conrelid
                JOIN pg_class f ON f.oid=k.confrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname=current_schema() AND k.contype='f'"""))
            out.computeIfAbsent((String) k.get("child"), x -> new HashSet<>()).add((String) k.get("parent"));
        return out;
    }

    private static Map<String, Set<String>> viewSources(Function<String, List<Map<String, Object>>> rows) {
        Map<String, Set<String>> out = new HashMap<>();
        for (var k : rows.apply("""
                SELECT DISTINCT v.relname::text AS child, t.relname::text AS parent
                FROM pg_rewrite w
                JOIN pg_class v ON v.oid=w.ev_class
                JOIN pg_namespace n ON n.oid=v.relnamespace
                JOIN pg_depend d ON d.classid='pg_rewrite'::regclass AND d.objid=w.oid
                                 AND d.refclassid='pg_class'::regclass
                JOIN pg_class t ON t.oid=d.refobjid
                WHERE n.nspname=current_schema() AND v.relkind IN ('v','m') AND t.oid<>v.oid"""))
            out.computeIfAbsent((String) k.get("child"), x -> new HashSet<>()).add((String) k.get("parent"));
        return out;
    }
}
