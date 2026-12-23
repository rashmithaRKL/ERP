package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * MB-7a: the permission catalogue in {@code docs/api/permissions.json} and {@code docs/api/PERMISSIONS.md} is generated
 * from the running application's handler mappings and today's access maps ({@link PermissionCatalogue}). This test
 * fails when a route has no permission (a read without a {@link ReadAccess} rule, a route missing from the committed
 * catalogue, a workspace write without a role check that {@link PermissionCatalogue#UNGUARDED_BY_DESIGN} does not
 * list), a role check cannot be resolved, a page's web roles differ from the server's page table, or a committed file
 * is stale; {@code -Dpermissions.write=true} rewrites both files.
 *
 * <p>It also proves the source reading against the running API: every role a scanned check leaves out is refused
 * with 403 on the record-bound actions that take no request body, and every workspace role, ADMIN included, is refused
 * every platform (operator console) endpoint. {@code lk.dexlanka.erp.PermissionCatalogueCrossCheckTest} holds the
 * committed catalogue against {@code RoleAccessMatrixTest} and {@code entitlements/modules.json}.
 */
class PermissionCatalogueTest extends IntegrationTestBase {
    private static final Path JSON = Path.of("../../docs/api/permissions.json");
    private static final Path MARKDOWN = Path.of("../../docs/api/PERMISSIONS.md");
    private static final Pattern VARIABLE = Pattern.compile("\\{[^}]+}");
    private static final String ROLE_DENIED = "Your role cannot perform this action";
    private static final String OPERATOR_ONLY = "OPERATOR_ONLY";

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private ModuleCatalog modules;

    private PermissionCatalogue catalogue;
    private Map<String, Object> built;

    @BeforeEach
    void build() {
        catalogue = PermissionCatalogue.fromSources(
                mappings.getHandlerMethods(), modules, ApprovalPolicyService.ALL_TYPES, approverRoles());
        built = catalogue.build();
    }

    /** A document type's built-in approver roles ({@code ApprovalPolicyService.defaults}, package-private). */
    @SuppressWarnings("unchecked")
    static Function<String, List<String>> approverRoles() {
        return type -> {
            try {
                var defaults = ApprovalPolicyService.class.getDeclaredMethod("defaults", String.class);
                defaults.setAccessible(true);
                var policy = (ApprovalPolicyService.Policy) defaults.invoke(null, type);
                return policy.approverRoles();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> permissions() {
        return (List<Map<String, Object>>) built.get("permissions");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> endpointRows() {
        var rows = new ArrayList<Map<String, Object>>();
        for (var p : permissions()) {
            var e = (List<Map<String, Object>>) p.get("endpoints");
            if (e != null) rows.addAll(e);
        }
        return rows;
    }

    /** {@code METHOD /path} or {@code METHOD /path?params}, as {@link PermissionCatalogue.Endpoint#key()}. */
    static String key(Map<String, Object> row) {
        return row.get("method") + " " + row.get("path") + (row.containsKey("params") ? "?" + row.get("params") : "");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyEndpointBelongsToExactlyOnePermission() {
        var endpoints = catalogue.endpoints();
        assertThat(endpoints).as("/api endpoints found").hasSizeGreaterThan(700);
        var findings = (Map<String, Object>) built.get("findings");
        assertThat((List<String>) findings.get("unmappedRoutes"))
                .as("routes without a permission: give every GET a ReadAccess rule")
                .isEmpty();
        var seen = new HashSet<String>();
        var twice = new ArrayList<String>();
        for (var row : endpointRows()) {
            String key = key(row);
            if (!seen.add(key)) twice.add(key);
        }
        assertThat(twice).as("endpoints in more than one permission").isEmpty();
        var missing = endpoints.stream()
                .map(PermissionCatalogue.Endpoint::key)
                .filter(k -> !seen.contains(k))
                .toList();
        assertThat(missing).as("endpoints without a permission").isEmpty();
        assertThat(seen).hasSameSizeAs(endpoints);
    }

    /**
     * Every route Spring serves is in the committed {@code permissions.json} under the permission the catalogue derives
     * for it, and every committed route still exists: a new route fails here with its name until the catalogue is
     * regenerated and reviewed.
     */
    @Test
    @SuppressWarnings("unchecked")
    void everyRouteIsInTheCommittedCatalogue() throws IOException {
        var committed = new LinkedHashMap<String, String>();
        var file = (Map<String, Object>) new ObjectMapper().readValue(Files.readString(JSON), Map.class);
        for (var p : (List<Map<String, Object>>) file.get("permissions")) {
            var rows = (List<Map<String, Object>>) p.get("endpoints");
            if (rows != null) for (var row : rows) committed.put(key(row), (String) p.get("id"));
        }
        var live = new LinkedHashMap<String, String>();
        for (var p : permissions()) {
            var rows = (List<Map<String, Object>>) p.get("endpoints");
            if (rows != null) for (var row : rows) live.put(key(row), (String) p.get("id"));
        }
        var unmapped = new ArrayList<String>();
        var moved = new ArrayList<String>();
        for (var e : catalogue.endpoints()) {
            String id = committed.get(e.key());
            if (id == null) unmapped.add(e.key() + " -> " + live.get(e.key()));
            else if (!id.equals(live.get(e.key()))) moved.add(e.key() + " " + id + " -> " + live.get(e.key()));
        }
        var gone = committed.keySet().stream()
                .filter(k ->
                        catalogue.endpoints().stream().noneMatch(e -> e.key().equals(k)))
                .toList();
        String hint = ": review and regenerate with " + PermissionCatalogue.REGENERATE;
        assertThat(unmapped)
                .as("routes missing from docs/api/permissions.json" + hint)
                .isEmpty();
        assertThat(moved).as("routes whose permission changed" + hint).isEmpty();
        assertThat(gone)
                .as("routes in docs/api/permissions.json that no longer exist" + hint)
                .isEmpty();
    }

    /**
     * A workspace write that reaches no {@code Actor.allow} or approval-policy check is open to every signed-in role, so
     * each one must be listed with its reason; a new one fails until it gets a check or a reviewed reason.
     */
    @Test
    @SuppressWarnings("unchecked")
    void everyWorkspaceWriteHasARoleCheckOrAReviewedReason() {
        var findings = (Map<String, Object>) built.get("findings");
        var unguarded = ((List<Map<String, Object>>) findings.get("actionsWithoutRoleCheck"))
                .stream().map(PermissionCatalogueTest::key).toList();
        assertThat(unguarded)
                .as("workspace writes without a role check: add Actor.allow, or list the route with its reason in"
                        + " PermissionCatalogue.UNGUARDED_BY_DESIGN")
                .isSubsetOf(PermissionCatalogue.UNGUARDED_BY_DESIGN.keySet());
        assertThat(PermissionCatalogue.UNGUARDED_BY_DESIGN.keySet())
                .as("UNGUARDED_BY_DESIGN entries that now have a role check or no longer exist: remove them")
                .isSubsetOf(unguarded);
    }

    /**
     * The operator console is a separate set of {@code platform} permissions: every {@code /api/operator/**} route is
     * one, held by the platform operator alone (no workspace role, ADMIN included), and its writes need a step-up.
     */
    @Test
    @SuppressWarnings("unchecked")
    void operatorRoutesArePlatformPermissionsOutsideTheWorkspaceRoles() {
        int console = 0;
        for (var p : permissions()) {
            boolean platform = "platform".equals(p.get("kind"));
            assertThat(((String) p.get("id")).startsWith("platform."))
                    .as(p.get("id") + " id prefix")
                    .isEqualTo(platform);
            var rows = (List<Map<String, Object>>) p.get("endpoints");
            if (platform) {
                assertThat(p.get("roles")).as(p.get("id") + " workspace roles").isEqualTo(List.of());
                assertThat(p.get("principal")).isEqualTo(PermissionCatalogue.PLATFORM_PRINCIPAL);
                assertThat(p.get("modules")).as(p.get("id") + " plan modules").isEqualTo(List.of());
            }
            if (rows == null) continue;
            for (var row : rows) {
                boolean consoleRoute = ((String) row.get("path")).startsWith("/api/operator/");
                assertThat(consoleRoute).as(key(row) + " in " + p.get("id")).isEqualTo(platform);
                if (!consoleRoute) continue;
                console++;
                assertThat(row.get("access")).isEqualTo("platform");
                boolean write = !"GET".equals(row.get("method"));
                boolean session = List.of(OperatorStepUp.ROUTE, OperatorSessions.KEEP_ALIVE)
                        .contains(row.get("path"));
                assertThat(Boolean.TRUE.equals(row.get("stepUp")))
                        .as(key(row) + " needs a step-up")
                        .isEqualTo(write && !session);
            }
        }
        assertThat(console).as("operator console routes").isGreaterThan(25);
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyCheckResolvesAndPagesMatchTheServer() {
        var findings = (Map<String, Object>) built.get("findings");
        assertThat((List<Object>) findings.get("unresolvedChecks"))
                .as("role checks the scanner cannot read: teach RoleGuardScanner the pattern")
                .isEmpty();
        assertThat((List<Object>) findings.get("pageMismatches"))
                .as("pages whose routes.tsx roles differ from ReadAccess.PAGES")
                .isEmpty();
        for (var p : permissions()) {
            var roles = (List<String>) p.get("roles");
            if (!roles.isEmpty() && !"approval".equals(p.get("kind")))
                assertThat(roles).as(p.get("id") + " is held by ADMIN").contains("ADMIN");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void knownChecksAreReadFromTheSources() {
        var byId = new LinkedHashMap<String, Map<String, Object>>();
        for (var p : permissions()) byId.put((String) p.get("id"), p);

        // a literal allow
        assertThat(byId.get("manufacturing.complete").get("roles")).isEqualTo(List.of("ADMIN", "OPERATOR"));
        // an approval policy (PURCHASE_ORDER defaults to PLANNER)
        var approve = byId.get("purchases.orders.approve");
        var checks = (List<Map<String, Object>>) ((List<Map<String, Object>>) approve.get("endpoints"))
                .getFirst()
                .get("checks");
        assertThat(checks).extracting(c -> c.get("kind")).containsExactly("approval-policy");
        assertThat(approve.get("roles")).isEqualTo(List.of("ADMIN", "PLANNER"));
        assertThat((List<String>) byId.get("approval.purchase_order.approve").get("checkedBy"))
                .contains("POST /api/purchases/orders/{id}/approve");
        // a constant in another class (PosAccess.MANAGERS) and a statically imported one (AccountingRules.FINANCE)
        assertThat(byId.get("pos.registers.create").get("roles")).isEqualTo(List.of("ADMIN", "SALES"));
        assertThat(byId.get("accounting.journals.create").get("roles")).isEqualTo(List.of("ADMIN", "FINANCE"));
        // a collection constant passed as CONSTANT.toArray(String[]::new) (BackdatingControl.APPROVERS)
        assertThat(byId.get("backdating.requests.approve").get("roles")).isEqualTo(List.of("ADMIN", "FINANCE"));
        // the operator console: platform permissions, writes behind a step-up, the step-up itself not
        assertThat(byId.get("platform.workspaces.suspend").get("stepUp")).isEqualTo(true);
        assertThat(byId.get("platform.step_up").get("stepUp")).isNull();
        assertThat(byId.get("platform.workspaces.read").get("roles")).isEqualTo(List.of());
        // a read rule, a state section, a page, a field class
        assertThat(byId.get("purchases.read").get("roles")).isEqualTo(List.of("ADMIN", "PLANNER", "WAREHOUSE"));
        assertThat(byId.get("state.accounting.read").get("roles")).isEqualTo(List.of("ADMIN", "FINANCE"));
        assertThat(byId.get("page.pos.open").get("roles")).isEqualTo(List.of("ADMIN", "SALES", "FINANCE", "CASHIER"));
        assertThat((List<String>) byId.get("field.cost.view").get("fields")).contains("estimated_cost");
    }

    /**
     * The scanned checks hold at runtime: on every record-bound action without a request body (a random record id, so
     * an allowed role could only reach a 404), each role the checks leave out is refused with the role message.
     */
    @Test
    @SuppressWarnings("unchecked")
    void scannedChecksRefuseEveryOtherRole() throws Exception {
        var tenant = createTenant("Permission catalogue");
        var actors = new LinkedHashMap<String, Actor>();
        for (String role : ReadAccess.ROLES) actors.put(role, createUser(tenant.id(), role));
        var handlers = new LinkedHashMap<String, PermissionCatalogue.Endpoint>();
        for (var e : catalogue.endpoints()) handlers.put(e.key(), e);

        var failures = new ArrayList<String>();
        int probed = 0;
        for (var p : permissions()) {
            if (!"action".equals(p.get("kind"))) continue;
            for (var row : (List<Map<String, Object>>) p.get("endpoints")) {
                if (!"workspace".equals(row.get("access")) || Boolean.TRUE.equals(row.get("conditional"))) continue;
                var checks = (List<Map<String, Object>>) row.get("checks");
                if (checks == null || checks.isEmpty()) continue;
                String path = (String) row.get("path");
                var endpoint = handlers.get(key(row));
                if (!probeable(endpoint)) continue;
                var roles = (List<String>) row.get("roles");
                String concrete = concrete(endpoint);
                for (String role : ReadAccess.ROLES) {
                    if (roles.contains(role)) continue;
                    var result = mvc.perform(commandRequest(concrete, null).with(as(actors.get(role))))
                            .andReturn();
                    probed++;
                    String body = result.getResponse().getContentAsString();
                    if (result.getResponse().getStatus() != 403 || !body.contains(ROLE_DENIED))
                        failures.add(role + " POST " + path + " -> "
                                + result.getResponse().getStatus() + " " + body);
                }
            }
        }
        assertThat(probed).as("denied actions probed").isGreaterThan(300);
        assertThat(failures)
                .as("roles the scanned checks leave out but the API lets through")
                .isEmpty();
    }

    /**
     * The operator console refuses every workspace role, ADMIN included, with 403 {@code OPERATOR_ONLY} on every
     * platform endpoint, before the handler or the request body is reached.
     */
    @Test
    @SuppressWarnings("unchecked")
    void everyWorkspaceRoleIsRefusedEveryPlatformPermission() throws Exception {
        var tenant = createTenant("Platform permissions");
        var actors = new LinkedHashMap<String, Actor>();
        for (String role : ReadAccess.ROLES) actors.put(role, createUser(tenant.id(), role));
        var failures = new ArrayList<String>();
        int probed = 0;
        for (var e : catalogue.endpoints()) {
            if (!e.path().startsWith("/api/operator/")) continue;
            String path = concrete(e);
            for (var actor : actors.values()) {
                var request = e.method().equals("GET") ? get(path) : commandRequest(path, null);
                var result = mvc.perform(request.with(as(actor))).andReturn();
                probed++;
                String body = result.getResponse().getContentAsString();
                if (result.getResponse().getStatus() != 403 || !body.contains(OPERATOR_ONLY))
                    failures.add(actor.role() + " " + e.key() + " -> "
                            + result.getResponse().getStatus() + " " + body);
            }
        }
        assertThat(probed).as("platform endpoints probed").isGreaterThan(25 * ReadAccess.ROLES.size());
        assertThat(failures).as("platform endpoints a workspace role reaches").isEmpty();
    }

    /** The endpoint's path with a random value of the right type for each path variable. */
    private static String concrete(PermissionCatalogue.Endpoint e) {
        var numeric = new HashSet<String>();
        for (var parameter : e.handler().getMethodParameters()) {
            var variable = parameter.getParameterAnnotation(PathVariable.class);
            if (variable == null) continue;
            parameter.initParameterNameDiscovery(new org.springframework.core.DefaultParameterNameDiscoverer());
            String name = !variable.value().isEmpty() ? variable.value() : parameter.getParameterName();
            var type = parameter.getParameterType();
            if (Number.class.isAssignableFrom(type) || (type.isPrimitive() && type != boolean.class)) numeric.add(name);
        }
        var m = VARIABLE.matcher(e.path());
        var out = new StringBuilder();
        while (m.find()) {
            String name = m.group().substring(1, m.group().length() - 1);
            m.appendReplacement(out, numeric.contains(name) ? "2099" : id());
        }
        m.appendTail(out);
        return out.toString();
    }

    /** POST, at least one path variable, no request body, no required query parameter. */
    private static boolean probeable(PermissionCatalogue.Endpoint e) {
        if (e == null || !e.method().equals("POST") || !e.path().contains("{")) return false;
        for (var parameter : e.handler().getMethodParameters()) {
            var body = parameter.getParameterAnnotation(RequestBody.class);
            if (body != null && body.required()) return false;
            var param = parameter.getParameterAnnotation(RequestParam.class);
            if (param != null
                    && param.required()
                    && param.defaultValue().equals(org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE))
                return false;
            var header = parameter.getParameterAnnotation(RequestHeader.class);
            if (header != null
                    && header.required()
                    && !"Idempotency-Key".equals(header.value())
                    && !"Idempotency-Key".equals(header.name())) return false;
            if (parameter.getParameterAnnotation(PathVariable.class) != null) continue;
        }
        return true;
    }

    @Test
    void committedFilesAreCurrent() throws IOException {
        String json = json(built);
        String markdown = PermissionCatalogue.markdown(built);
        if (Boolean.getBoolean("permissions.write")) {
            Files.writeString(JSON, json);
            Files.writeString(MARKDOWN, markdown);
        }
        String hint = "stale: regenerate with " + PermissionCatalogue.REGENERATE;
        assertThat(JSON).as("docs/api/permissions.json " + hint).exists();
        assertThat(normalize(Files.readString(JSON)))
                .as("docs/api/permissions.json " + hint)
                .isEqualTo(json);
        assertThat(normalize(Files.readString(MARKDOWN)))
                .as("docs/api/PERMISSIONS.md " + hint)
                .isEqualTo(markdown);
    }

    static String json(Map<String, Object> catalogue) throws IOException {
        var printer = new DefaultPrettyPrinter(
                        Separators.createDefaultInstance().withObjectFieldValueSpacing(Separators.Spacing.AFTER))
                .withObjectIndenter(new DefaultIndenter("  ", "\n"));
        return new ObjectMapper().writer(printer).writeValueAsString(catalogue) + "\n";
    }

    private static String normalize(String s) {
        return s.replace("\r\n", "\n");
    }
}
