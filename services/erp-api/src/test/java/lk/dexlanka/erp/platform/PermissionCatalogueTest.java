package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;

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
 * fails when an endpoint has no permission, a role check cannot be resolved, a page's web roles differ from the
 * server's page table, or a committed file is stale; {@code -Dpermissions.write=true} rewrites both files.
 *
 * <p>It also proves the source reading against the running API: every role a scanned check leaves out is refused
 * with 403 on the record-bound actions that take no request body.
 */
class PermissionCatalogueTest extends IntegrationTestBase {
    private static final Path JSON = Path.of("../../docs/api/permissions.json");
    private static final Path MARKDOWN = Path.of("../../docs/api/PERMISSIONS.md");
    private static final Pattern VARIABLE = Pattern.compile("\\{[^}]+}");
    private static final String ROLE_DENIED = "Your role cannot perform this action";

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

    @Test
    void everyEndpointBelongsToExactlyOnePermission() {
        var endpoints = catalogue.endpoints();
        assertThat(endpoints).as("/api endpoints found").hasSizeGreaterThan(600);
        var seen = new HashSet<String>();
        var twice = new ArrayList<String>();
        for (var row : endpointRows()) {
            String key = row.get("method") + " " + row.get("path");
            if (!seen.add(key)) twice.add(key);
        }
        assertThat(twice).as("endpoints in more than one permission").isEmpty();
        var missing = endpoints.stream()
                .map(e -> e.method() + " " + e.path())
                .filter(k -> !seen.contains(k))
                .toList();
        assertThat(missing).as("endpoints without a permission").isEmpty();
        assertThat(seen).hasSameSizeAs(endpoints);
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
        for (var e : catalogue.endpoints()) handlers.put(e.method() + " " + e.path(), e);

        var failures = new ArrayList<String>();
        int probed = 0;
        for (var p : permissions()) {
            if (!"action".equals(p.get("kind"))) continue;
            for (var row : (List<Map<String, Object>>) p.get("endpoints")) {
                if (!"workspace".equals(row.get("access")) || Boolean.TRUE.equals(row.get("conditional"))) continue;
                var checks = (List<Map<String, Object>>) row.get("checks");
                if (checks == null || checks.isEmpty()) continue;
                String path = (String) row.get("path");
                var endpoint = handlers.get(row.get("method") + " " + path);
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
