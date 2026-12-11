package lk.dexlanka.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.ReadAccess;
import lk.dexlanka.erp.reporting.StateQuery;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * EP-1a: the read allow-list is generated against the real controller mappings. Every {@code GET} mapping under
 * {@code /api} that Spring registers must have a {@link ReadAccess} rule (a new endpoint without one fails here), and
 * every role is refused, with 403, every read whose rule does not list it. The page table in {@link ReadAccess} must
 * match the role table of {@link RoleAccessMatrixTest} (and so {@code routes.tsx}).
 */
class ReadAccessDenyByDefaultTest extends IntegrationTestBase {
    private static final Pattern VARIABLE = Pattern.compile("\\{[^}]+}");
    private static final String DENIED = "Your role cannot view this information";

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private StateQuery state;

    /** Every {@code /api} mapping that answers GET (a mapping without a method condition answers every method). */
    private List<String> readMappings() {
        var reads = new TreeSet<String>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            var methods = info.getMethodsCondition().getMethods();
            if (!methods.isEmpty() && !methods.contains(RequestMethod.GET)) return;
            for (String pattern : info.getPatternValues()) if (pattern.startsWith("/api/")) reads.add(pattern);
        });
        return List.copyOf(reads);
    }

    @Test
    void everyReadMappingHasARuleAndAdminReadsEverything() {
        var reads = readMappings();
        assertThat(reads).as("GET mappings found").hasSizeGreaterThan(200);
        var missing = reads.stream().filter(p -> ReadAccess.rule(p).isEmpty()).toList();
        assertThat(missing)
                .as("GET mappings without a ReadAccess rule: add one to ReadAccess.RULES")
                .isEmpty();
        var adminDenied = reads.stream()
                .filter(p -> !p.startsWith("/api/operator/"))
                .filter(p -> !ReadAccess.allows("ADMIN", p))
                .toList();
        assertThat(adminDenied).as("ADMIN reads everything").isEmpty();
    }

    @Test
    void aReadWithoutARuleIsDeniedToEveryRoleAndNoRuleIsStale() {
        for (String role : ReadAccess.ROLES)
            assertThat(ReadAccess.allows(role, "/api/brand-new-area/{id}"))
                    .as(role + " on an unruled endpoint")
                    .isFalse();
        var reads = readMappings();
        var stale = new ArrayList<String>();
        for (var rule : ReadAccess.RULES) {
            boolean used = reads.stream()
                    .anyMatch(p -> ReadAccess.rule(p).orElseThrow().equals(rule));
            if (!used) stale.add(rule.patterns().toString());
        }
        assertThat(stale).as("rules that no GET mapping reaches").isEmpty();
    }

    @Test
    void everyRoleIsRefusedEveryReadItsPagesDoNotMake() throws Exception {
        var tenant = createTenant("Read access");
        var actors = new LinkedHashMap<String, Actor>();
        for (String role : ReadAccess.ROLES) actors.put(role, createUser(tenant.id(), role));

        var failures = new ArrayList<String>();
        int denied = 0;
        for (String pattern : readMappings()) {
            String path = VARIABLE.matcher(pattern).replaceAll(id());
            for (String role : ReadAccess.ROLES) {
                if (ReadAccess.allows(role, pattern)) continue;
                var result = mvc.perform(get(path).with(as(actors.get(role)))).andReturn();
                denied++;
                int code = result.getResponse().getStatus();
                Object matched = result.getRequest().getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                String body = result.getResponse().getContentAsString();
                // The session guard refuses the operator console to workspace users before handler mapping.
                boolean console = pattern.startsWith("/api/operator/");
                boolean refused = console || (pattern.equals(matched) && body.contains(DENIED));
                if (code != 403 || !refused)
                    failures.add(role + " GET " + pattern + " -> " + code + " " + matched + " " + body);
            }
        }
        assertThat(denied).as("denied reads checked").isGreaterThan(500);
        assertThat(failures).as("reads a role must not make").isEmpty();
    }

    @Test
    void pageTableMatchesTheRoleAccessMatrix() {
        for (var page : RoleAccessMatrixTest.PAGES) {
            Set<String> expected = page.roles() == null ? Set.copyOf(ReadAccess.ROLES) : page.roles();
            if (page.path().equals("/settings")) continue;
            for (String role : ReadAccess.ROLES)
                assertThat(ReadAccess.canOpen(role, page.path()))
                        .as(role + " opens " + page.path())
                        .isEqualTo(expected.contains(role));
        }
    }

    @Test
    void everyStateSectionHasARule() {
        var keys = state.keys();
        assertThat(keys).as("state sections without a ReadAccess.STATE rule").allMatch(ReadAccess.STATE::containsKey);
        assertThat(ReadAccess.STATE.keySet())
                .as("ReadAccess.STATE keys that no state section has")
                .allMatch(keys::contains);
        for (String key : keys)
            assertThat(ReadAccess.stateAllows("ADMIN", key))
                    .as("ADMIN reads " + key)
                    .isTrue();
    }

    @Test
    void stateOmitsSectionsOutsideEachRolesPages() throws Exception {
        var tenant = createTenant("State sections");
        var failures = new ArrayList<String>();
        var bodies = new LinkedHashMap<String, Map<String, Object>>();
        for (String role : ReadAccess.ROLES) {
            var body = json(query(createUser(tenant.id(), role), "/api/state?days=14"));
            bodies.put(role, body);
            for (String key : state.keys()) {
                if (ReadAccess.stateAllows(role, key) || !body.containsKey(key)) continue;
                boolean placeholder = ReadAccess.STATE_PLACEHOLDERS.contains(key)
                        && body.get(key) instanceof List<?> list
                        && list.isEmpty();
                if (!placeholder) failures.add(role + " receives " + key);
            }
        }
        assertThat(failures).as("restricted state sections").isEmpty();
        for (String role : List.of("OPERATOR", "VIEWER")) {
            var body = bodies.get(role);
            for (String key : List.of("purchases", "sales", "mrp", "boms", "bomLines"))
                assertThat(body.get(key)).as(role + " " + key).isEqualTo(List.of());
            assertThat(body).doesNotContainKeys("bomCosts", "salesLines", "financial", "accounting", "receivables");
            assertThat(body).containsKeys("items", "lots", "orders", "machines", "inspections");
        }
        assertThat(bodies.get("ADMIN")).containsKeys("bomCosts", "financial");
        assertThat(bodies.get("PLANNER")).containsKeys("bomCosts", "financial");
    }
}
