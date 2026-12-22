package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * V113 (MB-0h): every tenant {@code /api} route belongs to exactly one optional module or is declared part of the
 * base, every catalog pattern still reaches a route, and a workspace without a module is refused every one of its
 * routes (403 {@code MODULE_NOT_ENTITLED}) and sees none of its {@code /api/state} sections.
 */
class ModuleRouteCoverageTest extends IntegrationTestBase {
    private static final Pattern VARIABLE = Pattern.compile("\\{[^}]+}");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private ModuleCatalog catalog;

    private record Route(RequestMethod method, String pattern, String contentType) {}

    /** Every tenant {@code /api} route (the operator console has its own guard) with one method each. */
    private List<Route> routes() {
        var result = new ArrayList<Route>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            var methods = info.getMethodsCondition().getMethods();
            var consumes = info.getConsumesCondition().getConsumableMediaTypes();
            String type = consumes.isEmpty()
                    ? "application/json"
                    : consumes.iterator().next().toString();
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/") || pattern.startsWith("/api/operator/")) continue;
                if (methods.isEmpty()) result.add(new Route(RequestMethod.GET, pattern, type));
                for (var method : methods) result.add(new Route(method, pattern, type));
            }
        });
        return result;
    }

    @Test
    void everyTenantRouteBelongsToOneModuleOrToTheBase() {
        var routes = routes();
        assertThat(routes).hasSizeGreaterThan(400);
        var undeclared = new TreeSet<String>();
        var ambiguous = new TreeSet<String>();
        for (var route : routes) {
            if (!catalog.declared(route.pattern())) undeclared.add(route.method() + " " + route.pattern());
            var claimants = catalog.claimants(route.pattern());
            if (claimants.size() > 1) ambiguous.add(route.pattern() + " " + claimants);
        }
        assertThat(undeclared)
                .as("routes in no module: add them to a module or, deliberately, to CORE's api in modules.json")
                .isEmpty();
        assertThat(ambiguous).as("routes claimed by more than one module").isEmpty();
    }

    @Test
    void everyCatalogPatternReachesARouteAndEveryStateSectionExists() {
        var parser = new PathPatternParser();
        var paths =
                routes().stream().map(r -> PathContainer.parsePath(r.pattern())).toList();
        var stale = new TreeSet<String>();
        for (var module : catalog.modules()) {
            var patterns = new ArrayList<String>(module.api());
            patterns.addAll(module.except());
            for (String pattern : patterns) {
                var parsed = parser.parse(pattern);
                if (paths.stream().noneMatch(parsed::matches)) stale.add(module.code() + " " + pattern);
            }
            for (String key : module.state())
                if (!ReadAccess.STATE.containsKey(key)) stale.add(module.code() + " state " + key);
        }
        assertThat(stale)
                .as("catalog patterns or state sections that match nothing")
                .isEmpty();
    }

    @Test
    void aWorkspaceWithoutAModuleIsRefusedEveryRouteAndStateSectionOfIt() throws Exception {
        var routes = routes();
        var failures = new ArrayList<String>();
        int refused = 0;
        for (String module : catalog.optionalCodes()) {
            var off = withDependents(module);
            var on = catalog.optionalCodes().stream()
                    .filter(c -> !off.contains(c))
                    .toList();
            var tenant = createTenant("Without " + module);
            var admin = createUser(tenant.id(), "ADMIN");
            update(
                    "INSERT INTO workspace_modules(tenant_id,modules,revision,reason) "
                            + "VALUES(?,string_to_array(?,','),1,'Module coverage test')",
                    tenant.id(),
                    String.join(",", on));
            for (var route : routes) {
                if (!catalog.moduleFor(route.pattern())
                        .map(m -> m.code().equals(module))
                        .orElse(false)) continue;
                String path = VARIABLE.matcher(route.pattern()).replaceAll(id());
                var result = mvc.perform(
                                request(HttpMethod.valueOf(route.method().name()), path)
                                        .with(as(admin))
                                        .with(csrf())
                                        .header("Idempotency-Key", id())
                                        .contentType(route.contentType())
                                        .content("{}"))
                        .andReturn();
                refused++;
                String body = result.getResponse().getContentAsString();
                Map<String, Object> answer = body.startsWith("{") ? s.decode(body) : Map.of();
                if (result.getResponse().getStatus() != 403
                        || !"MODULE_NOT_ENTITLED".equals(answer.get("code"))
                        || !module.equals(answer.get("module")))
                    failures.add(module + " " + route.method() + " " + route.pattern() + " -> "
                            + result.getResponse().getStatus() + " " + body);
            }
            var state = json(query(admin, "/api/state"));
            for (String code : off) {
                for (String key : catalog.module(code).orElseThrow().state()) {
                    Object value = state.get(key);
                    if (value != null && !List.of().equals(value))
                        failures.add(module + " off but /api/state shows " + key + " of " + code);
                }
            }
            String open = module.equals("INVENTORY") ? "/api/items" : "/api/inventory/lots";
            int status = query(admin, open).andReturn().getResponse().getStatus();
            if (status != 200) failures.add(module + " off also closed " + open + " -> " + status);
        }
        assertThat(refused).as("module routes checked").isGreaterThan(300);
        assertThat(failures)
                .as("module routes a workspace without the module could use")
                .isEmpty();
    }

    /** {@code module} and every module that requires it, directly or through another module. */
    private Set<String> withDependents(String module) {
        var result = new LinkedHashSet<String>(List.of(module));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String code : List.copyOf(result))
                for (String dependent : catalog.requiredBy(code)) grew |= result.add(dependent);
        }
        return result;
    }
}
