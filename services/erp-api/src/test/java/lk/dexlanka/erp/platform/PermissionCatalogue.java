package lk.dexlanka.erp.platform;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.http.server.PathContainer;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * MB-7a: the permission catalogue, generated from today's access maps (no behaviour change). Every {@code /api}
 * endpoint Spring registers belongs to exactly one permission:
 *
 * <ul>
 *   <li>{@code read} — one per {@link ReadAccess} rule (the read allow-list the interceptor enforces);
 *   <li>{@code action} — every other endpoint (the API's writes are all {@code POST}), its roles taken from the
 *       {@link Actor#allow} and approval-policy checks the handler reaches ({@link RoleGuardScanner});
 *   <li>{@code platform} — the platform operator console ({@code /api/operator/**}): held by the platform operator
 *       ({@value #PLATFORM_PRINCIPAL}) alone, never by a workspace role, ADMIN included ({@code EntitlementInterceptor}
 *       answers {@code OPERATOR_ONLY}); its writes need a fresh step-up ({@link OperatorStepUp});
 * </ul>
 *
 * and alongside them {@code state} ({@link ReadAccess#STATE} sections), {@code page} (the web navigation in
 * {@code routes.tsx}, checked against {@link ReadAccess#PAGES}), {@code field} ({@link FieldAccess} groups) and
 * {@code approval} (approval-policy document types, their built-in approver roles) permissions.
 *
 * <p>Permission ids are derived, never typed: a read's id comes from its rule's first pattern, an action's from its
 * path (literal segments, then the verb, or {@code create}/{@code update}). Roles are listed in
 * {@link ReadAccess#ROLES} order; ADMIN holds every permission today (it passes every check).
 */
final class PermissionCatalogue {
    static final int VERSION = 1;

    /** The principal that holds the {@code platform} permissions ({@code /api/auth/me} {@code role} of an operator). */
    static final String PLATFORM_PRINCIPAL = "PLATFORM_OPERATOR";

    private static final String CONSOLE = "/api/operator/";

    /** The permission kinds, in catalogue order. */
    static final List<String> KINDS = List.of("read", "action", "state", "page", "field", "approval", "platform");

    /**
     * Workspace writes that reach no {@link Actor#allow} or approval-policy check on purpose, each with the reason. A new
     * write without a check fails {@code PermissionCatalogueTest}: add the check, or list it here after review.
     */
    static final Map<String, String> UNGUARDED_BY_DESIGN = Map.ofEntries(
            Map.entry(
                    "POST /api/auth/mfa/disable",
                    "Own account: turns off the caller's own two-step sign-in; refused when the MFA policy requires it for"
                            + " the caller's role"),
            Map.entry(
                    "POST /api/auth/company",
                    "Own session: switches to another company the caller is an active member of (404 otherwise); the"
                            + " role of that membership then applies (MB-28a CompanySwitch)"),
            Map.entry("POST /api/auth/mfa/enable", "Own account: the caller's own two-step sign-in"),
            Map.entry("POST /api/auth/mfa/recovery-codes", "Own account: the caller's own recovery codes"),
            Map.entry("POST /api/auth/mfa/setup", "Own account: the caller's own two-step sign-in"),
            Map.entry("POST /api/auth/mfa/verify", "Own account: the caller's own two-step sign-in"),
            Map.entry("POST /api/auth/password", "Own account: the caller's own password"),
            Map.entry(
                    "POST /api/auth/email-verification/send",
                    "Own account: e-mails the caller's own address a confirmation link (3 an hour, V129)"),
            Map.entry(
                    "POST /api/auth/sessions/revoke-others",
                    "Own account: signs out the caller's own other browsers, across their workspaces (V129)"),
            Map.entry(
                    "POST /api/auth/sessions/{id}/revoke",
                    "Own account: signs out one of the caller's own browsers; another person's id answers 404 (V129)"),
            Map.entry(
                    "POST /api/auth/workspace",
                    "Own session: switches to another workspace the caller's person is an active member of (404"
                            + " otherwise); that membership's role then applies (V129 WorkspaceSwitch)"),
            Map.entry(
                    "POST /api/tax/calculate",
                    "Read-only preview: computes tax and stores nothing (EntitlementInterceptor READ_PREVIEWS)"),
            Map.entry(
                    "POST /api/workforce/attendance/clock-in",
                    "Every role records its own time; acting for another employee needs a supervisor role"
                            + " (WorkforceRules.supervisor)"),
            Map.entry(
                    "POST /api/workforce/attendance/{id}/clock-out",
                    "Every role records its own time; acting for another employee needs a supervisor role"
                            + " (WorkforceRules.supervisor)"),
            Map.entry(
                    "POST /api/workforce/leave/requests",
                    "Every role requests its own leave; requesting for another employee needs a supervisor role"
                            + " (WorkforceRules.supervisor)"),
            Map.entry(
                    "POST /api/workforce/leave/requests/{id}/cancel",
                    "Every role cancels its own leave request; another employee's needs a supervisor role"
                            + " (WorkforceRules.supervisor)"),
            Map.entry(
                    "POST /api/workforce/timesheets/submit",
                    "Every role submits its own timesheet; another employee's needs a supervisor role"
                            + " (WorkforceRules.supervisor)"));

    /** Last path segments that name an action (anything else after a collection is a sub-collection: create). */
    static final Set<String> VERBS = Set.of(
            "activate",
            "allocate",
            "apply",
            "apply-template",
            "approve",
            "ask",
            "calculate",
            "cancel",
            "change-plan",
            "check",
            "clock-in",
            "clock-out",
            "close",
            "commit",
            "complete",
            "confirm",
            "contain",
            "copy",
            "correct",
            "deactivate",
            "decision",
            "delete",
            "disable",
            "discard",
            "dispatch",
            "enable",
            "end",
            "finalise",
            "finish",
            "generate",
            "import",
            "inspect",
            "keep-alive",
            "lift",
            "make-current",
            "notify",
            "online-check",
            "override",
            "pause",
            "pin",
            "post",
            "prepare",
            "preview",
            "print",
            "publish",
            "quote",
            "reactivate",
            "recalculate",
            "receive",
            "recover",
            "refresh",
            "reject",
            "release",
            "remove",
            "reopen",
            "reprint",
            "reset",
            "reset-mfa",
            "reset-password",
            "resolve",
            "resume",
            "retry",
            "return",
            "reverse",
            "review",
            "setup-done",
            "start",
            "step-up",
            "submit",
            "suspend",
            "unlock",
            "unmatch",
            "use-plan",
            "validate",
            "verify",
            "void");

    /** Last path segments that name one settings-like record per parent: posting to them updates it. */
    static final Set<String> SINGLETONS = Set.of(
            "branding",
            "credit-limit",
            "credit-policy",
            "customer",
            "image",
            "kit",
            "licence",
            "lifecycle",
            "modules",
            "organization",
            "password",
            "preferred",
            "profile",
            "retail",
            "scale-label",
            "settings",
            "status",
            "stock-levels",
            "type",
            "workspace-branding",
            "workspace-theme");

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+");
    private static final PathPatternParser PARSER = new PathPatternParser();

    /**
     * One {@code /api} endpoint: an HTTP method (or ANY), a mapping pattern and the mapping's request-parameter
     * condition ({@code format=xlsx}; empty for none), which tells apart two handlers on one method and path.
     */
    record Endpoint(String method, String path, String params, HandlerMethod handler) {
        String key() {
            return method + " " + path + (params.isEmpty() ? "" : "?" + params);
        }
    }

    private final List<Endpoint> endpoints;
    private final RoleGuardScanner scanner;
    private final ModuleCatalog modules;
    private final Function<String, List<String>> approvalRoles;
    private final List<String> approvalTypes;
    private final String routesSource;
    private final Set<String> publicPaths;

    PermissionCatalogue(
            Map<RequestMappingInfo, HandlerMethod> mappings,
            RoleGuardScanner scanner,
            ModuleCatalog modules,
            List<String> approvalTypes,
            Function<String, List<String>> approvalRoles,
            String routesSource,
            String securityConfigSource) {
        this.endpoints = endpoints(mappings);
        this.scanner = scanner;
        this.modules = modules;
        this.approvalTypes = approvalTypes;
        this.approvalRoles = approvalRoles;
        this.routesSource = routesSource;
        this.publicPaths = publicPaths(securityConfigSource);
    }

    static PermissionCatalogue fromSources(
            Map<RequestMappingInfo, HandlerMethod> mappings,
            ModuleCatalog modules,
            List<String> approvalTypes,
            Function<String, List<String>> approvalRoles) {
        try {
            return new PermissionCatalogue(
                    mappings,
                    new RoleGuardScanner(Path.of("src/main/java"), approvalRoles),
                    modules,
                    approvalTypes,
                    approvalRoles,
                    Files.readString(Path.of("../../apps/erp-web/src/app/routes.tsx")),
                    Files.readString(Path.of("src/main/java/lk/dexlanka/erp/platform/SecurityConfig.java")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    List<Endpoint> endpoints() {
        return endpoints;
    }

    // ------------------------------------------------------------------ build

    /** The catalogue as an ordered JSON-ready map. */
    Map<String, Object> build() {
        var permissions = new ArrayList<Map<String, Object>>();
        var findings = new LinkedHashMap<String, Object>();
        var unguarded = new ArrayList<Map<String, Object>>();
        var unresolved = new ArrayList<Map<String, Object>>();
        var narrowed = new ArrayList<Map<String, Object>>();
        var unmapped = new ArrayList<String>();

        // read: one per ReadAccess rule, in match order
        var readsByRule = new LinkedHashMap<ReadAccess.Rule, List<Map<String, Object>>>();
        for (var rule : ReadAccess.RULES) readsByRule.put(rule, new ArrayList<>());
        // action: one per derived id
        var actions = new TreeMap<String, List<Map<String, Object>>>();
        var approvals = new TreeMap<String, List<String>>();
        // platform: the operator console, one per derived id
        var platform = new TreeMap<String, List<Map<String, Object>>>();

        for (var e : endpoints) {
            boolean read = e.method().equals("GET") || e.method().equals("ANY");
            if (access(e).equals("platform")) {
                platform.computeIfAbsent(platformId(e.method(), e.path()), k -> new ArrayList<>())
                        .add(platformRow(e));
                continue;
            }
            var guard = scanner.scan(
                    e.handler().getBeanType(), e.handler().getMethod().getName());
            var row = endpointRow(e, guard);
            for (var c : guard.checks()) {
                if (c.kind().equals(RoleGuardScanner.Check.UNRESOLVED)) {
                    var u = new LinkedHashMap<String, Object>();
                    u.put("method", e.method());
                    u.put("path", e.path());
                    u.put("check", c.detail());
                    u.put("at", c.at());
                    unresolved.add(u);
                }
                if (c.kind().equals(RoleGuardScanner.Check.APPROVAL_POLICY))
                    approvals
                            .computeIfAbsent(c.detail(), k -> new ArrayList<>())
                            .add(e.method() + " " + e.path());
            }
            if (read) {
                var rule = ReadAccess.rule(e.path()).orElse(null);
                if (rule == null) {
                    unmapped.add(e.key() + " (no ReadAccess rule)");
                    continue;
                }
                var service = guard.roles();
                if (guard.found() && service != null) {
                    var effective = ordered(
                            rule.roles().stream().filter(service::contains).toList());
                    if (!effective.equals(ordered(rule.roles()))) {
                        var n = new LinkedHashMap<String, Object>();
                        n.put("path", e.path());
                        n.put("roles", effective);
                        if (guard.branched()) {
                            // Only some requests reach the check: the rule's roles read the rest.
                            row.put("conditional", true);
                            row.put("narrowedRoles", effective);
                            n.put("when", guard.conditions());
                        } else row.put("roles", effective);
                        narrowed.add(n);
                    }
                }
                readsByRule.get(rule).add(row);
            } else {
                if (!guard.found() && access(e).equals("workspace")) {
                    var u = new LinkedHashMap<String, Object>();
                    u.put("method", e.method());
                    u.put("path", e.path());
                    u.put("handler", handler(e));
                    if (!guard.notes().isEmpty()) u.put("roleLogic", guard.notes());
                    String reason = UNGUARDED_BY_DESIGN.get(e.key());
                    if (reason != null) u.put("reason", reason);
                    unguarded.add(u);
                }
                actions.computeIfAbsent(actionId(e.method(), e.path()), k -> new ArrayList<>())
                        .add(row);
            }
        }

        var readIds = new LinkedHashSet<String>();
        readsByRule.forEach((rule, rows) -> {
            // The operator console's NO_ROLE rule: its endpoints are platform permissions.
            if (rows.isEmpty() && rule.roles().isEmpty()) return;
            String id = readId(rule);
            if (!readIds.add(id)) throw new IllegalStateException("Duplicate read permission id " + id);
            var p = permission(id, "read", rule.reason());
            p.put("modules", modulesOf(rows));
            p.put("roles", ordered(rule.roles()));
            p.put("source", "ReadAccess.RULES " + rule.patterns());
            var classes = fieldClasses(rule.patterns());
            if (!classes.isEmpty()) p.put("fieldClasses", classes);
            p.put("endpoints", rows);
            permissions.add(p);
        });

        actions.forEach((id, rows) -> {
            if (readIds.contains(id)) throw new IllegalStateException("Action id collides with a read id: " + id);
            var p = permission(id, "action", describeAction(id, rows));
            p.put("modules", modulesOf(rows));
            var roles = new TreeSet<String>();
            boolean conditional = false;
            var distinct = new LinkedHashSet<Object>();
            for (var r : rows) {
                @SuppressWarnings("unchecked")
                var rr = (List<String>) r.get("roles");
                roles.addAll(rr);
                distinct.add(rr);
                conditional |= Boolean.TRUE.equals(r.get("conditional"));
            }
            p.put("roles", ordered(roles));
            if (conditional || distinct.size() > 1) p.put("conditional", true);
            p.put("source", "Actor.allow / approval policy checks reached from the handler");
            p.put("endpoints", rows);
            permissions.add(p);
        });

        for (var entry : new TreeMap<>(ReadAccess.STATE).entrySet()) {
            String key = entry.getKey();
            var p = permission("state." + slug(key) + ".read", "state", "/api/state section " + key);
            String module = modules.stateModule(key);
            p.put("modules", List.of(module == null ? ModuleCatalog.CORE : module));
            p.put("roles", ordered(entry.getValue()));
            p.put("source", "ReadAccess.STATE");
            if (ReadAccess.STATE_PLACEHOLDERS.contains(key)) p.put("hiddenAs", "empty list");
            p.put("stateKey", key);
            permissions.add(p);
        }

        var pageMismatches = new ArrayList<String>();
        for (var page : pages()) {
            var p = permission(page.id(), "page", "Open " + page.label() + " (" + page.path() + ")");
            p.put("modules", List.of(page.module()));
            p.put("roles", page.webRoles());
            p.put("source", "apps/erp-web/src/app/routes.tsx (navigation), ReadAccess.PAGES (server)");
            p.put("path", page.path());
            if (page.action() != null) p.put("pageAction", page.action());
            if (!page.path().equals("/settings") && !page.webRoles().equals(page.serverRoles()))
                pageMismatches.add(page.path() + " web " + page.webRoles() + " server " + page.serverRoles());
            permissions.add(p);
        }

        for (var group : FieldAccess.Group.values()) {
            var p = permission(
                    "field." + group.name().toLowerCase(Locale.ROOT) + ".view", "field", fieldDescription(group));
            p.put("modules", List.of(ModuleCatalog.CORE));
            p.put("roles", ordered(FieldAccess.ROLES.get(group)));
            p.put("source", "FieldAccess.ROLES");
            p.put("fieldClass", group.name());
            p.put(
                    "fields",
                    FieldAccess.FIELDS.entrySet().stream()
                            .filter(f -> f.getValue() == group)
                            .map(Map.Entry::getKey)
                            .sorted()
                            .toList());
            var scoped = FieldAccess.SCOPED.stream()
                    .filter(s -> s.group() == group)
                    .map(s -> s.pattern() + " " + s.parent() + "." + s.field())
                    .sorted()
                    .toList();
            if (!scoped.isEmpty()) p.put("scopedFields", scoped);
            permissions.add(p);
        }

        for (String type : approvalTypes) {
            var p = permission(
                    "approval." + slug(type.toLowerCase(Locale.ROOT)) + ".approve",
                    "approval",
                    "Approve a " + type.toLowerCase(Locale.ROOT).replace('_', ' ')
                            + " under its approval policy (roles are tenant-configurable; these are the built-in"
                            + " defaults)");
            p.put("modules", List.of(ModuleCatalog.CORE));
            var roles = new TreeSet<>(approvalRoles.apply(type));
            roles.add("ADMIN");
            p.put("roles", ordered(roles));
            p.put("source", "ApprovalPolicyService defaults; Administration → Approval policies");
            p.put("documentType", type);
            p.put(
                    "checkedBy",
                    approvals.getOrDefault(type, List.of()).stream().sorted().toList());
            permissions.add(p);
        }

        platform.forEach((id, rows) -> {
            var p = permission(id, "platform", describeAction(id, rows));
            p.put("modules", List.of());
            p.put("roles", List.of());
            p.put("principal", PLATFORM_PRINCIPAL);
            if (rows.stream().anyMatch(r -> Boolean.TRUE.equals(r.get("stepUp")))) p.put("stepUp", true);
            p.put(
                    "source",
                    "EntitlementInterceptor principal boundary (OPERATOR_ONLY), ReadAccess NO_ROLE rule, OperatorStepUp");
            p.put("endpoints", rows);
            permissions.add(p);
        });

        for (var p : permissions) {
            String id = (String) p.get("id");
            if (!ID.matcher(id).matches()) throw new IllegalStateException("Invalid permission id " + id);
        }
        var ids = permissions.stream().map(p -> (String) p.get("id")).toList();
        if (new LinkedHashSet<>(ids).size() != ids.size())
            throw new IllegalStateException("Duplicate permission ids: " + duplicates(ids));

        findings.put("unmappedRoutes", unmapped);
        findings.put("actionsWithoutRoleCheck", unguarded);
        findings.put("unresolvedChecks", unresolved);
        findings.put("readsNarrowedByService", narrowed);
        findings.put("pageMismatches", pageMismatches);

        var root = new LinkedHashMap<String, Object>();
        root.put(
                "$comment",
                "Generated by PermissionCatalogueTest (MB-7a) from ReadAccess, Actor.allow checks, approval policies,"
                        + " FieldAccess, entitlements/modules.json, routes.tsx and the operator console guards. Do not"
                        + " edit by hand; see docs/api/PERMISSIONS.md for how to regenerate.");
        root.put("version", VERSION);
        root.put("roles", ReadAccess.ROLES);
        root.put("platformPrincipal", PLATFORM_PRINCIPAL);
        var counts = new LinkedHashMap<String, Object>();
        counts.put("endpoints", endpoints.size());
        counts.put("permissions", permissions.size());
        for (String kind : KINDS)
            counts.put(
                    kind,
                    permissions.stream().filter(p -> kind.equals(p.get("kind"))).count());
        root.put("counts", counts);
        root.put("permissions", permissions);
        root.put("findings", findings);
        return root;
    }

    // ------------------------------------------------------------------ endpoints

    /** A console endpoint: the platform operator only; its writes need a fresh step-up. */
    private static Map<String, Object> platformRow(Endpoint e) {
        var row = new LinkedHashMap<String, Object>();
        row.put("method", e.method());
        row.put("path", e.path());
        if (!e.params().isEmpty()) row.put("params", e.params());
        row.put("handler", handler(e));
        row.put("access", "platform");
        boolean unsafe = !e.method().equals("GET")
                && !e.method().equals("HEAD")
                && !e.method().equals("OPTIONS");
        if (unsafe && !e.path().equals(OperatorStepUp.ROUTE) && !e.path().equals(OperatorSessions.KEEP_ALIVE))
            row.put("stepUp", true);
        return row;
    }

    private Map<String, Object> endpointRow(Endpoint e, RoleGuardScanner.Guard guard) {
        var row = new LinkedHashMap<String, Object>();
        row.put("method", e.method());
        row.put("path", e.path());
        if (!e.params().isEmpty()) row.put("params", e.params());
        row.put("handler", handler(e));
        row.put("module", module(e.path()));
        String access = access(e);
        row.put("access", access);
        if (warehouseScoped(e)) row.put("warehouseScoped", true);
        boolean read = e.method().equals("GET") || e.method().equals("ANY");
        if (!read) {
            var roles = guard.found() && guard.roles() != null ? ordered(guard.roles()) : ReadAccess.ROLES;
            row.put("roles", roles);
            if (guard.conditional()) row.put("conditional", true);
        }
        if (!guard.checks().isEmpty()) {
            var checks = new ArrayList<Map<String, Object>>();
            for (var c : guard.checks()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("kind", c.kind());
                m.put("at", c.at());
                if (!c.roles().isEmpty()) m.put("roles", c.roles());
                m.put("detail", c.detail());
                if (c.when() != null) m.put("when", c.when());
                checks.add(m);
            }
            row.put("checks", checks);
        }
        if (!guard.notes().isEmpty()) row.put("roleLogic", guard.notes());
        return row;
    }

    /** {@code public} (signed out too), {@code platform} (the operator console) or {@code workspace}. */
    private String access(Endpoint e) {
        if (publicPaths.contains(e.path())) return "public";
        if (e.path().startsWith(CONSOLE)) return "platform";
        return "workspace";
    }

    private static String handler(Endpoint e) {
        return e.handler().getBeanType().getSimpleName() + "#"
                + e.handler().getMethod().getName();
    }

    private String module(String path) {
        return modules.moduleFor(path).map(ModuleCatalog.Module::code).orElse(ModuleCatalog.CORE);
    }

    private static List<String> modulesOf(List<Map<String, Object>> rows) {
        return rows.stream()
                .map(r -> (String) r.get("module"))
                .distinct()
                .sorted()
                .toList();
    }

    private static boolean warehouseScoped(Endpoint e) {
        if (!e.handler().hasMethodAnnotation(WarehouseScopedRoute.class)) return false;
        String field = e.method().equals("GET") ? "GET" : e.method().equals("POST") ? "POST" : null;
        if (field == null) return false;
        try {
            var f = WarehouseAccessEnforcement.class.getDeclaredField(field);
            f.setAccessible(true);
            return ((Set<?>) f.get(null)).contains(e.path());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static List<Endpoint> endpoints(Map<RequestMappingInfo, HandlerMethod> mappings) {
        var out = new ArrayList<Endpoint>();
        mappings.forEach((info, handler) -> {
            var methods = info.getMethodsCondition().getMethods();
            String params = info.getParamsCondition().getExpressions().stream()
                    .map(Object::toString)
                    .sorted()
                    .collect(Collectors.joining("&"));
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/")) continue;
                if (methods.isEmpty()) out.add(new Endpoint("ANY", pattern, params, handler));
                for (RequestMethod m : methods) out.add(new Endpoint(m.name(), pattern, params, handler));
            }
        });
        out.sort(Comparator.comparing(Endpoint::path)
                .thenComparing(Endpoint::method)
                .thenComparing(Endpoint::params));
        return List.copyOf(out);
    }

    /** The paths SecurityConfig opens to signed-out clients ({@code requestMatchers(...).permitAll()}). */
    private static Set<String> publicPaths(String securityConfig) {
        var out = new TreeSet<String>();
        var m = Pattern.compile("requestMatchers\\(([^)]*)\\)\\s*\\.permitAll\\(\\)")
                .matcher(securityConfig);
        while (m.find()) {
            var literal = Pattern.compile("\"([^\"]+)\"").matcher(m.group(1));
            while (literal.find()) out.add(literal.group(1));
        }
        if (out.isEmpty()) throw new IllegalStateException("No permitAll paths found in SecurityConfig");
        return out;
    }

    // ------------------------------------------------------------------ ids

    /**
     * {@code GET /api/operator/workspaces/{id}} → {@code platform.workspaces.read}, {@code POST
     * /api/operator/workspaces/{id}/suspend} → {@code platform.workspaces.suspend}: the console path below
     * {@code /api/operator}, named like a read or an action.
     */
    static String platformId(String method, String path) {
        String rest = "/api/" + path.substring(CONSOLE.length());
        boolean read = method.equals("GET") || method.equals("ANY");
        return "platform." + (read ? literals(rest) + ".read" : actionId(method, rest));
    }

    /** {@code /api/purchases/orders/*} → {@code purchases.orders.read}. */
    static String readId(ReadAccess.Rule rule) {
        return literals(rule.patterns().getFirst()) + ".read";
    }

    /**
     * {@code POST /api/purchases/orders} → {@code purchases.orders.create}, {@code .../orders/{id}} →
     * {@code purchases.orders.update}, {@code .../orders/{id}/approve} → {@code purchases.orders.approve},
     * {@code .../orders/{id}/receipts} → {@code purchases.orders.receipts.create}.
     */
    static String actionId(String method, String path) {
        var segments = segments(path);
        String last = segments.getLast();
        String base = literals(path);
        if (method.equals("DELETE")) return base + ".delete";
        if (last.startsWith("{")) return base + ".update";
        if (VERBS.contains(last)) return base;
        if (SINGLETONS.contains(last)) return base + ".update";
        return base + ".create";
    }

    private static List<String> segments(String path) {
        return List.of(path.substring("/api/".length()).split("/"));
    }

    private static String literals(String pattern) {
        return segments(pattern).stream()
                .filter(s -> !s.startsWith("{") && !s.contains("*"))
                .map(PermissionCatalogue::slug)
                .collect(Collectors.joining("."));
    }

    static String slug(String s) {
        return s.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_");
    }

    private static String describeAction(String id, List<Map<String, Object>> rows) {
        var paths =
                rows.stream().map(r -> r.get("method") + " " + r.get("path")).toList();
        return String.join(", ", paths);
    }

    private static List<String> fieldClasses(List<String> patterns) {
        var classes = new TreeSet<String>();
        for (var s : FieldAccess.SCOPED) {
            var scoped = PARSER.parse(s.pattern());
            for (String p : patterns) {
                String concrete = p.replace("/**", "/x").replace("*", "x");
                if (scoped.matches(PathContainer.parsePath(concrete)))
                    classes.add(s.group().name());
            }
        }
        return List.copyOf(classes);
    }

    private static String fieldDescription(FieldAccess.Group group) {
        return switch (group) {
            case COST -> "See production, maintenance and quality cost fields (order costs, BOM roll-ups, rates, COGS)";
            case STOCK_VALUE -> "See inventory value fields (lot unit cost, stock and movement values, standard cost)";
            case PURCHASE_PRICE -> "See supplier price fields (purchase order prices, invoice price variances)";
            case SALES_PRICE -> "See customer price fields (sales prices, totals, revenue, credit limits)";
        };
    }

    // ------------------------------------------------------------------ pages

    /** A web page: its route roles as the navigation applies them, and the server's page table. */
    record Page(
            String id,
            String path,
            String label,
            String module,
            List<String> webRoles,
            List<String> serverRoles,
            Map<String, Object> action) {}

    private static final Pattern ROUTE = Pattern.compile("(?m)^  \\{\\n    path: '([^']+)',");
    private static final Pattern ROUTE_ROLES = Pattern.compile("(?m)^    roles: \\[([^\\]]*)\\]");
    private static final Pattern ROUTE_LABEL = Pattern.compile("(?m)^    label: '([^']+)'");
    private static final Pattern INLINE_ACTION = Pattern.compile(
            "(?s)^    action: \\{\\s*(?:module: '\\w+',\\s*)?label: '([^']+)',\\s*roles: \\[([^\\]]*)\\]");
    private static final Pattern NAMED_ACTION = Pattern.compile("(?m)^    action: (\\w+),");
    private static final Pattern ACTION_CONST = Pattern.compile(
            "(?s)const (\\w+): PageAction = \\{\\s*(?:module: '\\w+',\\s*)?label: '([^']+)',\\s*roles: \\[([^\\]]*)\\]");

    List<Page> pages() {
        String source = routesSource.replace("\r\n", "\n");
        var consts = new LinkedHashMap<String, Map<String, Object>>();
        var c = ACTION_CONST.matcher(source);
        while (c.find()) consts.put(c.group(1), action(c.group(2), c.group(3)));

        var starts = new ArrayList<Integer>();
        var paths = new ArrayList<String>();
        var m = ROUTE.matcher(source);
        while (m.find()) {
            starts.add(m.start());
            paths.add(m.group(1));
        }
        if (paths.size() < 20) throw new IllegalStateException("routes.tsx: page registry not recognised");
        var out = new ArrayList<Page>();
        for (int i = 0; i < paths.size(); i++) {
            String block = source.substring(starts.get(i), i + 1 < starts.size() ? starts.get(i + 1) : source.length());
            String path = paths.get(i);
            var label = ROUTE_LABEL.matcher(block);
            String name = label.find() ? label.group(1) : path;
            String module = pageModule(path);
            var rolesMatch = ROUTE_ROLES.matcher(block);
            List<String> listed = rolesMatch.find() ? quoted(rolesMatch.group(1)) : null;
            var web = new ArrayList<String>();
            for (String role : ReadAccess.ROLES) {
                boolean visible =
                        (!role.equals("CASHIER") || "POS".equals(module)) && (listed == null || listed.contains(role));
                if (visible) web.add(role);
            }
            var server = ReadAccess.ROLES.stream()
                    .filter(r -> ReadAccess.canOpen(r, path))
                    .toList();
            Map<String, Object> action = null;
            int inlineAt = block.indexOf("\n    action: {");
            var named = NAMED_ACTION.matcher(block);
            if (inlineAt >= 0) {
                var inline = INLINE_ACTION.matcher(block.substring(inlineAt + 1));
                if (!inline.find())
                    throw new IllegalStateException("routes.tsx: action of " + path + " not recognised");
                action = action(inline.group(1), inline.group(2));
            } else if (named.find()) {
                action = consts.get(named.group(1));
                if (action == null)
                    throw new IllegalStateException("routes.tsx: action " + named.group(1) + " not found");
            }
            String id = "page." + (path.equals("/") ? "overview" : slug(path.substring(1))) + ".open";
            out.add(new Page(id, path, name, module, List.copyOf(web), server, action));
        }
        return out;
    }

    private String pageModule(String path) {
        for (String code : modules.optionalCodes()) {
            if (modulePagesFromJson(code).contains(path)) return code;
        }
        return ModuleCatalog.CORE;
    }

    private List<String> modulePagesFromJson(String code) {
        try {
            var json = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(Path.of("src/main/resources/entitlements/modules.json")
                            .toFile());
            for (var node : json.get("modules")) {
                if (!node.get("code").asText().equals(code)) continue;
                var pages = new ArrayList<String>();
                node.get("pages").forEach(p -> pages.add(p.asText()));
                return pages;
            }
            return List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, Object> action(String label, String roles) {
        var m = new LinkedHashMap<String, Object>();
        m.put("label", label);
        var listed = new TreeSet<>(quoted(roles));
        listed.add("ADMIN");
        m.put("roles", ordered(listed));
        return m;
    }

    private static List<String> quoted(String list) {
        var out = new ArrayList<String>();
        var q = Pattern.compile("'([A-Z_]+)'").matcher(list);
        while (q.find()) out.add(q.group(1));
        return out;
    }

    // ------------------------------------------------------------------ markdown

    static final String REGENERATE =
            "node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=PermissionCatalogueTest -Dpermissions.write=true";

    /** The human-readable catalogue, rendered from {@link #build()}'s map. */
    @SuppressWarnings("unchecked")
    static String markdown(Map<String, Object> catalogue) {
        var permissions = (List<Map<String, Object>>) catalogue.get("permissions");
        var findings = (Map<String, Object>) catalogue.get("findings");
        var counts = (Map<String, Object>) catalogue.get("counts");
        var out = new StringBuilder();
        out.append("# Permission catalogue (MB-7a)\n\n");
        out.append("<!-- Generated by PermissionCatalogueTest. Do not edit by hand. -->\n\n");
        out.append(
                "Generated from today's access maps, with no behaviour change: the read allow-list (`platform.ReadAccess`),\n");
        out.append(
                "the `Actor.allow` and approval-policy checks each handler reaches, the cost and price field groups\n");
        out.append("(`platform.FieldAccess`), the plan modules (`entitlements/modules.json`) and the web navigation\n");
        out.append(
                "(`apps/erp-web/src/app/routes.tsx`). The machine-readable copy is [`permissions.json`](permissions.json); the\n");
        out.append(
                "contract that later phases build on is [`permissions.openapi.json`](permissions.openapi.json) and section\n");
        out.append("\"MB-7a permission catalogue\" of [`API.md`](API.md).\n\n");
        out.append(
                "`PermissionCatalogueTest` fails when a route has no permission (a read without a `ReadAccess` rule, a route\n");
        out.append(
                "missing from the committed catalogue, or a workspace write without a role check that is not listed as\n");
        out.append(
                "self-service), a role check cannot be read, a page's web roles differ from the server's page table, or\n");
        out.append(
                "either file is stale. `PermissionCatalogueCrossCheckTest` holds the catalogue against `RoleAccessMatrixTest`\n");
        out.append("and `entitlements/modules.json`. Regenerate both files with\n\n");
        out.append("```\n").append(REGENERATE).append("\n```\n\n");
        out.append(
                "**Reading it.** Roles are today's fixed workspace roles; ADMIN passes every check, so it holds every\n");
        out.append("workspace permission. The operator console (`/api/operator/**`) is a separate set of `platform`\n");
        out.append(
                "permissions held only by the platform operator (`PLATFORM_OPERATOR`), never by a workspace role, ADMIN\n");
        out.append(
                "included; its writes also need a fresh step-up. Each endpoint's `access` is `public` (signed out too),\n");
        out.append(
                "`workspace` or `platform`. *Conditional* means the handler checks different roles depending on the\n");
        out.append(
                "action, the record or the request (all of them are listed under the endpoint in the JSON). A permission\n");
        out.append(
                "id is derived from paths, never typed: reads from the `ReadAccess` rule's first pattern, actions from\n");
        out.append(
                "the endpoint path (`…/{id}/approve` → `….approve`, a collection → `.create`, a record → `.update`).\n\n");

        out.append("## Summary\n\n| | Count |\n|---|---:|\n");
        counts.forEach(
                (k, v) -> out.append("| ").append(k).append(" | ").append(v).append(" |\n"));
        out.append("\n### Permissions held per role\n\n| Role |");
        var kinds = KINDS;
        for (String k : kinds) out.append(' ').append(k).append(" |");
        out.append("\n|---|");
        for (int i = 0; i < kinds.size(); i++) out.append("---:|");
        out.append('\n');
        for (String role : (List<String>) catalogue.get("roles")) {
            out.append("| ").append(role).append(" |");
            for (String k : kinds) {
                long n = permissions.stream()
                        .filter(p -> k.equals(p.get("kind")) && ((List<String>) p.get("roles")).contains(role))
                        .count();
                out.append(' ').append(n).append(" |");
            }
            out.append('\n');
        }
        out.append("| ").append(catalogue.get("platformPrincipal")).append(" (platform) |");
        for (String k : kinds) {
            long n = permissions.stream()
                    .filter(p -> k.equals(p.get("kind"))
                            && catalogue.get("platformPrincipal").equals(p.get("principal")))
                    .count();
            out.append(' ').append(n).append(" |");
        }
        out.append('\n');

        out.append("\n## Findings\n\n");
        var unmapped = (List<String>) findings.get("unmappedRoutes");
        out.append("Routes without a permission: ").append(unmapped.size()).append(" (the test keeps it at zero).\n\n");
        var unguarded = (List<Map<String, Object>>) findings.get("actionsWithoutRoleCheck");
        out.append("### Actions without a role check (")
                .append(unguarded.size())
                .append(")\n\n");
        out.append(
                "Workspace endpoints that change something but reach no `Actor.allow` or approval-policy check: every\n");
        out.append(
                "signed-in role may call them today. Each is listed on purpose (`PermissionCatalogue.UNGUARDED_BY_DESIGN`)\n");
        out.append(
                "with the reason; a new one fails the test until it gets a check or a reviewed reason. MB-7d reviews\n");
        out.append("them again.\n\n");
        if (unguarded.isEmpty()) out.append("None.\n");
        else {
            out.append(
                    "| Endpoint | Handler | Why it has no role check | Role logic on the way |\n|---|---|---|---|\n");
            for (var u : unguarded)
                out.append("| `")
                        .append(u.get("method"))
                        .append(' ')
                        .append(u.get("path"))
                        .append("` | ")
                        .append(u.get("handler"))
                        .append(" | ")
                        .append(u.containsKey("reason") ? u.get("reason") : "**not reviewed**")
                        .append(" | ")
                        .append(u.containsKey("roleLogic") ? String.join(", ", (List<String>) u.get("roleLogic")) : "")
                        .append(" |\n");
        }
        var narrowed = (List<Map<String, Object>>) findings.get("readsNarrowedByService");
        out.append("\n### Reads a service narrows below its `ReadAccess` rule (")
                .append(narrowed.size())
                .append(")\n\n");
        out.append(
                "A service check below the read rule. With a condition, only the requests that meet it are narrowed;\n");
        out.append("the rest answer the rule's roles.\n\n");
        if (narrowed.isEmpty()) out.append("None.\n");
        else {
            out.append("| Endpoint | Effective roles | When |\n|---|---|---|\n");
            for (var n : narrowed)
                out.append("| `GET ")
                        .append(n.get("path"))
                        .append("` | ")
                        .append(String.join(", ", (List<String>) n.get("roles")))
                        .append(" | ")
                        .append(
                                n.containsKey("when")
                                        ? "`" + String.join("`, `", (List<String>) n.get("when")) + "`"
                                        : "every request")
                        .append(" |\n");
        }
        var unresolved = (List<Map<String, Object>>) findings.get("unresolvedChecks");
        var mismatches = (List<String>) findings.get("pageMismatches");
        out.append("\n### Unresolved checks and page mismatches\n\n");
        out.append("Unresolved role checks: ")
                .append(unresolved.size())
                .append(". Pages whose web roles differ from the server: ")
                .append(mismatches.size())
                .append(". The test keeps both at zero.\n");

        section(
                out,
                permissions,
                "page",
                "Pages (web navigation)",
                "| Permission | Page | Roles | Page action |\n|---|---|---|---|\n",
                p -> {
                    var action = (Map<String, Object>) p.get("pageAction");
                    return "| `" + p.get("id") + "` | `" + p.get("path") + "` | " + roles(p) + " | "
                            + (action == null
                                    ? ""
                                    : action.get("label") + " (" + String.join(", ", (List<String>) action.get("roles"))
                                            + ")")
                            + " |\n";
                });
        section(
                out,
                permissions,
                "field",
                "Sensitive field classes",
                "| Permission | Roles | Fields |\n|---|---|---|\n",
                p -> {
                    var fields = new ArrayList<>((List<String>) p.get("fields"));
                    if (p.containsKey("scopedFields")) fields.addAll((List<String>) p.get("scopedFields"));
                    return "| `" + p.get("id") + "` | " + roles(p) + " | " + String.join(", ", fields) + " |\n";
                });
        section(
                out,
                permissions,
                "approval",
                "Approvals (approval policies)",
                "| Permission | Default roles | Checked by |\n|---|---|---|\n",
                p -> "| `" + p.get("id") + "` | " + roles(p) + " | " + code((List<String>) p.get("checkedBy"))
                        + " |\n");
        section(
                out,
                permissions,
                "state",
                "Workspace snapshot sections (`/api/state`)",
                "| Permission | Module | Roles |\n|---|---|---|\n",
                p -> "| `" + p.get("id") + "` | " + String.join(", ", (List<String>) p.get("modules")) + " | "
                        + roles(p) + (p.containsKey("hiddenAs") ? " (others: empty list)" : "") + " |\n");
        section(
                out,
                permissions,
                "read",
                "Reads (`ReadAccess` rules)",
                "| Permission | Description | Module | Roles | Endpoints |\n|---|---|---|---|---|\n",
                p -> "| `" + p.get("id") + "` | " + p.get("description") + " | "
                        + String.join(", ", (List<String>) p.get("modules")) + " | " + roles(p) + " | "
                        + endpointCell(p)
                        + " |\n");
        section(
                out,
                permissions,
                "action",
                "Actions",
                "| Permission | Module | Roles | Endpoints | Checked at |\n|---|---|---|---|---|\n",
                p -> "| `" + p.get("id") + "` | " + String.join(", ", (List<String>) p.get("modules")) + " | "
                        + roles(p)
                        + (Boolean.TRUE.equals(p.get("conditional")) ? " *(conditional)*" : "") + " | "
                        + endpointCell(p)
                        + " | "
                        + checkedAt(p) + " |\n");
        section(
                out,
                permissions,
                "platform",
                "Platform permissions (operator console, `PLATFORM_OPERATOR` only)",
                "| Permission | Step-up | Endpoints |\n|---|---|---|\n",
                p -> "| `" + p.get("id") + "` | " + (Boolean.TRUE.equals(p.get("stepUp")) ? "yes" : "no") + " | "
                        + endpointCell(p) + " |\n");
        return out.toString();
    }

    private static void section(
            StringBuilder out,
            List<Map<String, Object>> permissions,
            String kind,
            String title,
            String header,
            Function<Map<String, Object>, String> row) {
        var rows = permissions.stream().filter(p -> kind.equals(p.get("kind"))).toList();
        out.append("\n## ")
                .append(title)
                .append(" (")
                .append(rows.size())
                .append(")\n\n")
                .append(header);
        for (var p : rows) out.append(row.apply(p));
    }

    @SuppressWarnings("unchecked")
    private static String roles(Map<String, Object> p) {
        var roles = (List<String>) p.get("roles");
        if (roles.isEmpty()) return "*(no workspace role)*";
        if (roles.equals(ReadAccess.ROLES)) return "every role";
        if (roles.equals(ordered(ReadAccess.EVERY_ROLE))) return "every role but CASHIER";
        return String.join(", ", roles);
    }

    @SuppressWarnings("unchecked")
    private static String endpointCell(Map<String, Object> p) {
        var rows = (List<Map<String, Object>>) p.get("endpoints");
        return rows.stream()
                .map(r -> "`" + r.get("method") + " " + r.get("path")
                        + (r.containsKey("params") ? "?" + r.get("params") : "") + "`"
                        + ("public".equals(r.get("access")) ? " (public)" : "")
                        + (r.containsKey("roles") && !"action".equals(p.get("kind"))
                                ? " (" + String.join(", ", (List<String>) r.get("roles")) + ")"
                                : ""))
                .collect(Collectors.joining("<br>"));
    }

    @SuppressWarnings("unchecked")
    private static String checkedAt(Map<String, Object> p) {
        var at = new LinkedHashSet<String>();
        for (var r : (List<Map<String, Object>>) p.get("endpoints")) {
            var checks = (List<Map<String, Object>>) r.get("checks");
            if (checks == null) continue;
            for (var c : checks)
                at.add((c.get("at") + " " + c.get("detail") + (c.containsKey("when") ? " when " + c.get("when") : ""))
                        .replace("|", "\\|"));
        }
        return at.isEmpty() ? "*(none)*" : at.stream().map(a -> "`" + a + "`").collect(Collectors.joining("<br>"));
    }

    private static String code(List<String> items) {
        return items.isEmpty() ? "" : items.stream().map(i -> "`" + i + "`").collect(Collectors.joining("<br>"));
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> permission(String id, String kind, String description) {
        var p = new LinkedHashMap<String, Object>();
        p.put("id", id);
        p.put("kind", kind);
        p.put("description", description);
        return p;
    }

    /** {@code roles} in {@link ReadAccess#ROLES} order. */
    static List<String> ordered(java.util.Collection<String> roles) {
        return ReadAccess.ROLES.stream().filter(roles::contains).toList();
    }

    private static List<String> duplicates(List<String> ids) {
        var seen = new TreeSet<String>();
        return ids.stream().filter(id -> !seen.add(id)).distinct().toList();
    }
}
