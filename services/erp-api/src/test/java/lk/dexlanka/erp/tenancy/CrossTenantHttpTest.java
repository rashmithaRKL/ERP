package lk.dexlanka.erp.tenancy;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.Actor;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * MB-1g, every HTTP endpoint: a workspace user of A, aiming at workspace B's objects, gets no B data and changes
 * nothing in B. The cases are generated from every mapping Spring registers under {@code /api} and {@code /edge-api}
 * (a superset of the committed OpenAPI document, which supplies the request schemas where it has them):
 *
 * <ul>
 *   <li>every GET without a path variable, as A (with the required query parameters, and any {@code ...Id} filter
 *       set to one of B's ids): the answer carries none of B's ids;
 *   <li>every GET with path variables: first calibrated as B's owner, trying B's ids of the matching kind (from the
 *       table the path names, the {@code <name>_id} columns of B's rows, and the ids B's own list endpoint returns)
 *       until B's request answers 200; then A asks for that same object: refused (400/403/404/409/422) and nothing of
 *       B's in the answer;
 *   <li>every POST, as A, with B's ids in the path (the calibrated one where the GET sibling resolved) and a body
 *       generated from the OpenAPI request schema in which every {@code ...Id} field names one of B's objects of that
 *       kind: never a success on B's object, never a server error, nothing of B's in the answer;
 *   <li>afterwards: B's rows are unchanged (a per-table count and hash, {@link #MAINTAINED_BY_WORKERS} aside), and no
 *       row anywhere references a row of another workspace through a foreign key.
 * </ul>
 *
 * A server error fails the sweep too: under row-level security a forgotten workspace context is an error (42501), not
 * an empty answer. Runs as the runtime role (non-owner, NOBYPASSRLS).
 */
class CrossTenantHttpTest extends CrossTenantTestBase {
    private static final Path OPENAPI = Path.of("../../.openapi/openapi.json");
    private static final Pattern VARIABLE = Pattern.compile("\\{([^}]+)}");
    private static final Set<Integer> REFUSED = Set.of(400, 401, 403, 404, 405, 409, 415, 422);
    private static final int CANDIDATES = 6;

    /**
     * Templated reads where A may get 2xx for B's id because the variable only filters A's own rows (an empty or default
     * answer); they are still checked for B's data.
     */
    static final Map<String, String> VARIABLE_FILTERS_OWN_ROWS = Map.of();

    /** Successful POSTs naming one of B's objects in the path, each reviewed: A's own rows only, B unchanged. */
    static final Map<String, String> POST_SUCCEEDS_ON_OWN_ROWS = Map.of();

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Autowired
    ObjectMapper json;

    private JsonNode openapi;
    private final Map<String, List<String>> bIdsByTable = new TreeMap<>();
    private final Map<String, List<String>> bIdsByColumn = new TreeMap<>();
    private final Map<String, List<String>> bIdsByListPath = new TreeMap<>();
    private final Map<String, String> resolvedByPrefix = new TreeMap<>();

    /** One registered endpoint. */
    record Endpoint(String method, String pattern) implements Comparable<Endpoint> {
        @Override
        public int compareTo(Endpoint o) {
            return (pattern + " " + method).compareTo(o.pattern + " " + o.method);
        }

        boolean templated() {
            return pattern.contains("{");
        }

        @Override
        public String toString() {
            return method + " " + pattern;
        }
    }

    @Test
    void noEndpointGivesAWorkspaceUserAnotherWorkspacesDataOrChangesIt() throws Exception {
        long t0 = System.nanoTime();
        var w = workspaces();
        long tFixture = System.nanoTime();
        openapi = json.readTree(Files.readString(OPENAPI));
        var endpoints = endpoints();
        var documented = documented();
        var missing = new TreeSet<String>();
        for (Endpoint e : endpoints)
            if (!documented.contains(e.method() + " " + shape(e.pattern()))) missing.add(e.toString());
        // The document is kept by hand and lags the code; the sweep covers every registered mapping either way.
        System.out.printf("MB-1g: %d registered endpoints not in .openapi/openapi.json: %s%n", missing.size(), missing);

        Set<String> bIds = idsOf(w.b());
        indexIdsOf(w.b());
        // 1. B's own reads first (they audit exports): the ids its lists return, then for every templated read the
        // first
        // of B's ids of that kind that B itself can open.
        for (Endpoint e : endpoints)
            if (e.method().equals("GET") && !e.templated() && !e.pattern().startsWith("/edge-api"))
                harvest(e.pattern(), send(w.victim(), "GET", e.pattern(), query(e), null));
        var calibrated = new TreeMap<String, String>();
        var unresolved = new TreeMap<String, String>();
        for (Endpoint e : endpoints) {
            if (!e.method().equals("GET") || !e.templated()) continue;
            var statuses = new ArrayList<Integer>();
            for (String candidate : paths(e.pattern())) {
                int status = send(w.victim(), "GET", candidate, null, null).status();
                if (status == 200) {
                    calibrated.put(e.pattern(), candidate);
                    remember(e.pattern(), candidate);
                    break;
                }
                statuses.add(status);
            }
            if (!calibrated.containsKey(e.pattern())) unresolved.put(e.pattern(), statuses.toString());
        }
        drain(w.b());
        var before = fingerprint(w.b());
        long tCalibrated = System.nanoTime();

        var failures = new ArrayList<String>();
        var counts = new TreeMap<String, Integer>();
        // 2. A's reads without path variables.
        for (Endpoint e : endpoints) {
            if (!e.method().equals("GET") || e.templated()) continue;
            String path = e.pattern() + query(e);
            var r = send(w.attacker(), "GET", path, null, null);
            counts.merge("GET list", 1, Integer::sum);
            check(failures, e, r, bIds, path, false);
        }
        // 3. Templated reads: B's calibrated object, or B's first candidate.
        for (Endpoint e : endpoints) {
            if (!e.method().equals("GET") || !e.templated()) continue;
            String found = calibrated.get(e.pattern());
            String path = found != null ? found : paths(e.pattern()).getFirst();
            var r = send(w.attacker(), "GET", path, null, null);
            counts.merge("GET by id", 1, Integer::sum);
            boolean proven = found != null && namesObject(e.pattern());
            check(failures, e, r, bIds, path, proven && !VARIABLE_FILTERS_OWN_ROWS.containsKey(e.pattern()));
        }
        int resolved = calibrated.size();
        // 4. Writes, A aiming at B's objects (path and body).
        for (Endpoint e : endpoints) {
            if (e.method().equals("GET")) continue;
            var targets = e.templated() ? postPaths(e.pattern()) : List.of(e.pattern());
            for (String path : targets) {
                String body = body(e);
                var r = send(w.attacker(), e.method(), path, null, body);
                counts.merge(e.templated() ? "POST by id" : "POST", 1, Integer::sum);
                check(
                        failures,
                        e,
                        r,
                        bIds,
                        path + " " + body,
                        namesObject(e.pattern()) && !POST_SUCCEEDS_ON_OWN_ROWS.containsKey(e.pattern()));
            }
        }

        long tProbed = System.nanoTime();
        drain(w.b());
        var after = fingerprint(w.b());
        var changed = new TreeSet<String>();
        before.forEach((table, print) -> {
            if (!print.equals(after.get(table))) changed.add(table + " " + print + " -> " + after.get(table));
        });

        System.out.printf(
                "MB-1g HTTP sweep: %d endpoints (%d GET, %d other); requests %s; templated reads resolved on B %d,"
                        + " unresolved %d; B ids %d%n",
                endpoints.size(),
                endpoints.stream().filter(e -> e.method().equals("GET")).count(),
                endpoints.stream().filter(e -> !e.method().equals("GET")).count(),
                counts,
                resolved,
                unresolved.size(),
                bIds.size());
        System.out.printf(
                "MB-1g timings: fixture %d s, B calibration %d s, A probes %d s%n",
                (tFixture - t0) / 1_000_000_000,
                (tCalibrated - tFixture) / 1_000_000_000,
                (tProbed - tCalibrated) / 1_000_000_000);
        System.out.println("MB-1g unresolved templated reads (B's own statuses): " + unresolved);
        var soft = new SoftAssertions();
        soft.assertThat(failures).as("cross-tenant failures").isEmpty();
        soft.assertThat(changed).as("B's rows changed by A's requests").isEmpty();
        soft.assertThat(crossWorkspaceReferences())
                .as("rows referencing another workspace's rows")
                .isEmpty();
        soft.assertThat(endpoints).as("endpoints swept").hasSizeGreaterThan(800);
        soft.assertThat(resolved)
                .as("templated reads proven against B's own objects")
                .isGreaterThan(40);
        soft.assertAll();
    }

    // ------------------------------------------------------------------ checks

    private void check(List<String> failures, Endpoint e, Answer r, Set<String> bIds, String sent, boolean mustRefuse) {
        if (r.error() != null) {
            failures.add(e + " " + sent + " -> exception " + r.error());
            return;
        }
        if (r.status() >= 500) failures.add(e + " " + sent + " -> " + r.status() + " " + cut(r.body()));
        var leaked = leaked(r.body(), bIds, sent);
        if (!leaked.isEmpty()) failures.add(e + " " + sent + " -> " + r.status() + " leaks B ids " + leaked);
        if (mustRefuse && !REFUSED.contains(r.status()))
            failures.add(e + " " + sent + " -> " + r.status() + " on B's object " + cut(r.body()));
    }

    private static String cut(String body) {
        return body == null ? "" : body.length() > 300 ? body.substring(0, 300) : body;
    }

    /**
     * Rows whose foreign key names a row of another workspace: every foreign key between two tables that both have a
     * workspace column, over the whole database (every test class's data so far).
     */
    private List<String> crossWorkspaceReferences() {
        var found = new ArrayList<String>();
        for (var fk : db().queryForList("""
                SELECT c.conname::text AS name, ch.relname::text AS child, pa.relname::text AS parent,
                       array_to_string(ARRAY(SELECT a.attname FROM unnest(c.conkey) WITH ORDINALITY k(n,o)
                         JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=k.n ORDER BY k.o), ',') AS cols,
                       array_to_string(ARRAY(SELECT a.attname FROM unnest(c.confkey) WITH ORDINALITY k(n,o)
                         JOIN pg_attribute a ON a.attrelid=c.confrelid AND a.attnum=k.n ORDER BY k.o), ',') AS refs
                FROM pg_constraint c
                JOIN pg_class ch ON ch.oid=c.conrelid JOIN pg_namespace n ON n.oid=ch.relnamespace
                JOIN pg_class pa ON pa.oid=c.confrelid
                WHERE c.contype='f' AND n.nspname=current_schema() AND ch.relkind='r' AND pa.relkind='r'
                  AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid=c.conrelid AND a.attname='tenant_id')
                  AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid=c.confrelid AND a.attname='tenant_id')
                  AND NOT ('tenant_id' = ANY(ARRAY(SELECT a.attname::text FROM unnest(c.conkey) k(n)
                         JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=k.n)))
                ORDER BY 1""")) {
            String[] cols = fk.get("cols").toString().split(",");
            String[] refs = fk.get("refs").toString().split(",");
            var on = new ArrayList<String>();
            for (int i = 0; i < cols.length; i++) on.add("c." + cols[i] + "=p." + refs[i]);
            long n = db().queryForObject(
                            "SELECT count(*) FROM " + fk.get("child") + " c JOIN " + fk.get("parent") + " p ON "
                                    + String.join(" AND ", on) + " WHERE c.tenant_id<>p.tenant_id",
                            Long.class);
            if (n > 0) found.add(fk.get("name") + " (" + fk.get("child") + " -> " + fk.get("parent") + "): " + n);
        }
        return found;
    }

    // ------------------------------------------------------------------ requests

    record Answer(int status, String body, String error) {}

    private Answer send(Actor actor, String method, String path, String query, String body) {
        URI url = URI.create(query == null ? path : path + query);
        MockHttpServletRequestBuilder request = method.equals("GET")
                ? get(url)
                : request(HttpMethod.valueOf(method), url)
                        .with(csrf())
                        .header("Idempotency-Key", id())
                        .contentType("application/json")
                        .content(body == null ? "{}" : body);
        try {
            var result = mvc.perform(request.with(as(actor))).andReturn();
            var response = result.getResponse();
            return new Answer(response.getStatus(), response.getContentAsString(), null);
        } catch (Exception e) {
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            return new Answer(500, "", root.getClass().getSimpleName() + ": " + root.getMessage());
        }
    }

    /** Every mapping under /api and /edge-api: a mapping without a method answers GET and POST. */
    private List<Endpoint> endpoints() {
        var out = new TreeSet<Endpoint>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            var methods = info.getMethodsCondition().getMethods();
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/") && !pattern.startsWith("/edge-api/")) continue;
                if (methods.isEmpty()) {
                    out.add(new Endpoint("GET", pattern));
                    out.add(new Endpoint("POST", pattern));
                } else for (RequestMethod m : methods) out.add(new Endpoint(m.name(), pattern));
            }
        });
        return List.copyOf(out);
    }

    /** {@code METHOD /api/shape} of every OpenAPI operation, path variables blanked. */
    private Set<String> documented() {
        var out = new TreeSet<String>();
        String base = openapi.path("servers").path(0).path("url").asText("");
        openapi.path("paths")
                .fields()
                .forEachRemaining(p -> p.getValue()
                        .fieldNames()
                        .forEachRemaining(m -> out.add(m.toUpperCase(Locale.ROOT) + " " + shape(base + p.getKey()))));
        return out;
    }

    private static String shape(String pattern) {
        return VARIABLE.matcher(pattern).replaceAll("{}");
    }

    private JsonNode operation(Endpoint e) {
        String base = openapi.path("servers").path(0).path("url").asText("");
        var paths = openapi.path("paths");
        var names = paths.fieldNames();
        while (names.hasNext()) {
            String p = names.next();
            if (shape(base + p).equals(shape(e.pattern())))
                return paths.path(p).path(e.method().toLowerCase(Locale.ROOT));
        }
        return json.missingNode();
    }

    private JsonNode resolve(JsonNode node) {
        int guard = 0;
        while (node != null && node.has("$ref") && guard++ < 10) {
            String ref = node.get("$ref").asText();
            node = openapi.at(ref.substring(1));
        }
        return node;
    }

    /** The required query parameters, and every {@code ...Id} filter set to one of B's ids of that kind. */
    private String query(Endpoint e) {
        var parts = new ArrayList<String>();
        for (JsonNode p : operation(e).path("parameters")) {
            p = resolve(p);
            if (!"query".equals(p.path("in").asText())) continue;
            String name = p.path("name").asText();
            if (!p.path("required").asBoolean() && !idLike(name)) continue;
            Object value = sample(p.path("schema"), name, 0);
            if (value != null) parts.add(name + "=" + URLEncoder.encode(value.toString(), StandardCharsets.UTF_8));
        }
        return parts.isEmpty() ? "" : "?" + String.join("&", parts);
    }

    private String body(Endpoint e) throws Exception {
        var schema = operation(e)
                .path("requestBody")
                .path("content")
                .path("application/json")
                .path("schema");
        if (schema.isMissingNode()) return "{}";
        Object value = sample(schema, "", 0);
        return json.writeValueAsString(value == null ? Map.of() : value);
    }

    /** A value for {@code schema}: required fields, plus every id field naming one of B's objects of that kind. */
    private Object sample(JsonNode schema, String name, int depth) {
        schema = resolve(schema);
        if (schema == null || schema.isMissingNode() || depth > 5) return null;
        for (String combinator : List.of("allOf", "oneOf", "anyOf"))
            if (schema.has(combinator)) return sample(schema.get(combinator).get(0), name, depth + 1);
        if (schema.has("enum") && !schema.get("enum").isEmpty()) {
            var first = schema.get("enum").get(0);
            return first.isNumber() ? first.numberValue() : first.asText();
        }
        String type = schema.path("type").asText(schema.has("properties") ? "object" : "");
        switch (type) {
            case "object" -> {
                var out = new LinkedHashMap<String, Object>();
                var required = new LinkedHashSet<String>();
                schema.path("required").forEach(r -> required.add(r.asText()));
                schema.path("properties").fields().forEachRemaining(p -> {
                    if (required.contains(p.getKey()) || idLike(p.getKey()))
                        out.put(p.getKey(), sample(p.getValue(), p.getKey(), depth + 1));
                });
                return out;
            }
            case "array" -> {
                Object item = sample(schema.path("items"), singular(name), depth + 1);
                return item == null ? List.of() : List.of(item);
            }
            case "integer" -> {
                return schema.has("minimum") ? Math.max(1, schema.get("minimum").asLong()) : 1;
            }
            case "number" -> {
                return schema.has("minimum") ? Math.max(1, schema.get("minimum").asDouble()) : 1;
            }
            case "boolean" -> {
                return false;
            }
            case "string" -> {
                if (idLike(name))
                    return firstOr(idsFor(List.of(), stemOf(name)), workspaces().b());
                String format = schema.path("format").asText("");
                String lower = name.toLowerCase(Locale.ROOT);
                if (format.equals("date") || lower.endsWith("date") || lower.equals("from") || lower.equals("to"))
                    return LocalDate.now().toString();
                if (lower.equals("year")) return String.valueOf(LocalDate.now().getYear());
                if (format.equals("date-time")) return OffsetDateTime.now().toString();
                if (format.equals("email") || name.toLowerCase(Locale.ROOT).contains("email"))
                    return "probe-" + id().substring(0, 8) + "@example.test";
                int max = schema.path("maxLength").asInt(40);
                String text = "Cross-tenant probe";
                return text.substring(0, Math.max(1, Math.min(text.length(), max)));
            }
            default -> {
                return null;
            }
        }
    }

    /** Whether a path variable names an object (an id), not a year, date, code or kind that only selects A's rows. */
    private static boolean namesObject(String pattern) {
        var m = VARIABLE.matcher(pattern);
        while (m.find()) if (idLike(m.group(1))) return true;
        return false;
    }

    private static String firstOr(List<String> values, String fallback) {
        return values.isEmpty() ? fallback : values.getFirst();
    }

    private static boolean idLike(String name) {
        return name.equals("id") || name.endsWith("Id") || name.endsWith("Ids");
    }

    /** {@code customerId} -> {@code customer}, {@code workOrderIds} -> {@code work_order}. */
    private static String stemOf(String name) {
        String n = name.endsWith("Ids") ? name.substring(0, name.length() - 3) : name;
        if (n.endsWith("Id")) n = n.substring(0, n.length() - 2);
        return snake(n);
    }

    private static String snake(String s) {
        return s.replace('-', '_').replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    private static String singular(String s) {
        if (s.endsWith("ies")) return s.substring(0, s.length() - 3) + "y";
        if (s.endsWith("sses") || s.endsWith("xes") || s.endsWith("ches")) return s.substring(0, s.length() - 2);
        if (s.endsWith("s") && !s.endsWith("ss")) return s.substring(0, s.length() - 1);
        return s;
    }

    private static String plural(String s) {
        if (s.endsWith("y")) return s.substring(0, s.length() - 1) + "ies";
        if (s.endsWith("s") || s.endsWith("x") || s.endsWith("ch")) return s + "es";
        return s + "s";
    }

    // ------------------------------------------------------------------ B's ids by kind

    private void indexIdsOf(String tenant) {
        for (String table : db().queryForList("""
                SELECT c.table_name::text FROM information_schema.columns c
                JOIN information_schema.columns w ON w.table_schema=c.table_schema AND w.table_name=c.table_name
                     AND w.column_name='tenant_id'
                JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name
                WHERE c.table_schema=current_schema() AND c.column_name='id' AND t.table_type='BASE TABLE'
                  AND c.data_type IN ('text','uuid','character varying')""", String.class)) {
            var ids = db().queryForList(
                            "SELECT id::text FROM " + table + " WHERE tenant_id=? ORDER BY id LIMIT 3",
                            String.class,
                            tenant);
            if (!ids.isEmpty()) bIdsByTable.put(table, ids);
        }
        for (var c : db().queryForList("""
                SELECT c.table_name::text AS t, c.column_name::text AS c FROM information_schema.columns c
                JOIN information_schema.columns w ON w.table_schema=c.table_schema AND w.table_name=c.table_name
                     AND w.column_name='tenant_id'
                JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name
                WHERE c.table_schema=current_schema() AND t.table_type='BASE TABLE' AND c.column_name LIKE '%\\_id'
                  AND c.column_name NOT IN ('tenant_id') AND c.data_type IN ('text','uuid','character varying')""")) {
            String column = c.get("c").toString();
            var ids = db().queryForList(
                            "SELECT DISTINCT " + column + "::text FROM " + c.get("t") + " WHERE tenant_id=? AND "
                                    + column + " IS NOT NULL LIMIT 3",
                            String.class,
                            tenant);
            String stem = column.substring(0, column.length() - 3);
            for (String id : ids) {
                var list = bIdsByColumn.computeIfAbsent(stem, k -> new ArrayList<>());
                if (!list.contains(id) && list.size() < 6) list.add(id);
            }
        }
    }

    /** B's ids for a path variable: its list endpoint's ids, then the named table's, then the column stem's. */
    private List<String> idsFor(List<String> literals, String stem) {
        var out = new LinkedHashSet<String>();
        String seg = literals.isEmpty() ? null : snake(literals.getLast());
        String prev = literals.size() < 2 ? null : snake(literals.get(literals.size() - 2));
        var tables = new ArrayList<String>();
        var stems = new ArrayList<String>();
        if (stem == null && seg != null) {
            if (prev != null) tables.add(prev + "_" + seg);
            tables.add(seg);
            stems.add(singular(seg));
            if (prev != null) stems.add(prev + "_" + singular(seg));
            for (String t : bIdsByTable.keySet()) if (t.endsWith("_" + seg)) tables.add(t);
        } else if (stem != null) {
            stems.add(stem);
            if (seg != null) stems.add(singular(seg) + "_" + stem);
            tables.add(plural(stem));
            if (seg != null) tables.add(singular(seg) + "_" + plural(stem));
            for (String t : bIdsByTable.keySet()) if (t.endsWith("_" + plural(stem))) tables.add(t);
        }
        if (seg != null && prev != null) tables.add(singular(prev) + "_" + seg);
        for (String t : tables) for (String id : bIdsByTable.getOrDefault(t, List.of())) out.add(id);
        for (String s : stems) for (String id : bIdsByColumn.getOrDefault(s, List.of())) out.add(id);
        // Then any table with the kind as a word of its name (pickups -> pos_pickup_orders, journals ->
        // journal_entries).
        String word = stem != null ? stem : seg == null ? null : singular(seg);
        if (word != null)
            for (var t : bIdsByTable.entrySet())
                if (("_" + t.getKey() + "_").contains("_" + word + "_"))
                    out.add(t.getValue().getFirst());
        return List.copyOf(out);
    }

    /** Candidate URLs for a templated pattern, B's ids of the right kind in each variable. */
    private List<String> paths(String pattern) {
        Matcher m = VARIABLE.matcher(pattern);
        var literals = new ArrayList<String>();
        int at = 0;
        var variables = new ArrayList<List<String>>();
        var prefixes = new ArrayList<String>();
        while (m.find()) {
            for (String s : pattern.substring(at, m.start()).split("/")) if (!s.isEmpty()) literals.add(s);
            String prefix = pattern.substring(0, m.start() - 1);
            prefixes.add(prefix);
            String name = m.group(1);
            var values = new ArrayList<String>();
            String calibrated = resolvedByPrefix.get(prefix);
            if (calibrated != null) values.add(calibrated);
            if (idLike(name)) {
                values.addAll(bIdsByListPath.getOrDefault(prefix, List.of()));
                values.addAll(idsFor(literals, name.equals("id") ? null : stemOf(name)));
            } else values.addAll(nonIdValues(name, pattern));
            if (values.isEmpty()) values.add(workspaces().b());
            variables.add(values.stream().distinct().limit(CANDIDATES).toList());
            at = m.end();
        }
        var out = new ArrayList<String>();
        for (String first : variables.getFirst()) {
            String path = pattern;
            var fill = VARIABLE.matcher(path);
            var sb = new StringBuilder();
            int i = 0;
            while (fill.find()) {
                String value = i == 0 ? first : variables.get(i).getFirst();
                fill.appendReplacement(sb, Matcher.quoteReplacement(value));
                i++;
            }
            fill.appendTail(sb);
            out.add(sb.toString());
        }
        return out;
    }

    /** A's write targets: the object B's own read resolved under the same prefix, else B's first two candidates. */
    private List<String> postPaths(String pattern) {
        var all = paths(pattern);
        return all.subList(0, Math.min(all.size(), 2));
    }

    /** Remembers which of B's ids answered under each variable's prefix, for the writes and deeper reads. */
    private void remember(String pattern, String path) {
        String[] want = pattern.split("/");
        String[] got = path.split("/");
        if (want.length != got.length) return;
        var prefix = new StringBuilder();
        for (int i = 1; i < want.length; i++) {
            if (want[i].startsWith("{")) resolvedByPrefix.putIfAbsent(prefix.toString(), got[i]);
            prefix.append('/').append(want[i]);
        }
    }

    private List<String> nonIdValues(String name, String pattern) {
        String n = name.toLowerCase(Locale.ROOT);
        LocalDate today = LocalDate.now();
        if (n.equals("year")) return List.of(String.valueOf(today.getYear()), String.valueOf(today.getYear() - 1));
        if (n.equals("date") || n.equals("end") || n.endsWith("date")) return List.of(today.toString());
        if (n.equals("version")) return List.of("1");
        if (n.equals("language")) return List.of("en");
        if (n.equals("format")) return List.of("csv", "pdf");
        var values = new ArrayList<String>();
        for (JsonNode p : operation(new Endpoint("GET", pattern)).path("parameters")) {
            p = resolve(p);
            if (name.equals(p.path("name").asText()))
                p.path("schema").path("enum").forEach(v -> values.add(v.asText()));
        }
        values.addAll(bIdsByColumn.getOrDefault(snake(name), List.of()));
        if (values.isEmpty()) values.add("X");
        return values;
    }

    private static void collect(JsonNode node, List<String> ids, int depth) {
        if (ids.size() >= 4 || depth > 3) return;
        if (node.isArray())
            for (JsonNode item : node) {
                if (item.path("id").isTextual() && ids.size() < 4)
                    ids.add(item.get("id").asText());
                else collect(item, ids, depth + 1);
            }
        else if (node.isObject()) node.fields().forEachRemaining(f -> collect(f.getValue(), ids, depth + 1));
    }

    /** The ids in B's answer of a list endpoint: each object's {@code id} in its top-level or {@code items} array. */
    private void harvest(String path, Answer answer) {
        if (answer.status() != 200 || answer.body() == null || answer.body().isEmpty()) return;
        try {
            var root = json.readTree(answer.body());
            var ids = new ArrayList<String>();
            collect(root, ids, 0);
            if (!ids.isEmpty()) bIdsByListPath.put(path, ids);
        } catch (Exception ignored) {
            // Not JSON (a CSV export): nothing to harvest.
        }
    }
}
