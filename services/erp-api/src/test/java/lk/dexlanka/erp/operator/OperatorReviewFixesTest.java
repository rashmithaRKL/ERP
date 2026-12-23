package lk.dexlanka.erp.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.PlatformAudit;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

/**
 * Security review of MB-0h/0i, 22 December 2026: M5 (the client's administrators see every provider change to an
 * administrator login), L1 (platform audit entries of snapshot reads under concurrency), L4 (module gaps: item stock
 * figures, the dashboard metrics, opening-stock imports, analytics) and the operator's server-side workspace filters.
 */
class OperatorReviewFixesTest extends IntegrationTestBase {
    static final String CONSOLE = "/api/operator";
    static final Map<String, String> REASON = Map.of("reason", "Customer asked by phone, ticket 77");

    @Autowired
    OperatorQuery query;

    @Autowired
    OperatorModules modules;

    @Autowired
    PlatformAudit audit;

    Operator op;
    MockHttpSession operator;

    @BeforeEach
    void signInOperator() {
        op = OperatorFixture.operator(s.db(), "unused");
        operator = OperatorFixture.session(s.db(), op);
    }

    // ------------------------------------------------------------------ M5

    @Test
    void everyProviderChangeToAnAdministratorLoginReachesTheClientsAdministrators() throws Exception {
        String tenant = provision("Notice client " + id(), id() + "@example.test");
        var admin = createUser(tenant, "ADMIN");
        var planner = createUser(tenant, "PLANNER");
        state(admin)
                .andExpect(jsonPath("$.subscription.attention.providerActions").value(0));

        String admins = CONSOLE + "/workspaces/" + tenant + "/admins";
        String second = id() + "@example.test";
        var added = json(command(
                        operator,
                        admins,
                        Map.of("name", "Second administrator", "email", second, "reason", "New site manager"))
                .andExpect(status().isOk()));
        command(operator, admins + "/" + added.get("id") + "/activation-link", REASON)
                .andExpect(status().isOk());

        state(admin)
                .andExpect(jsonPath("$.subscription.attention.providerActions").value(2))
                .andExpect(jsonPath("$.subscription.providerActions[0].action")
                        .value("WORKSPACE_ADMIN_ACTIVATION_LINK_ISSUED"))
                .andExpect(jsonPath("$.subscription.providerActions[0].account").value(second))
                .andExpect(
                        jsonPath("$.subscription.providerActions[0].by").value(Matchers.endsWith("(service provider)")))
                .andExpect(jsonPath("$.subscription.providerActions[0].detail")
                        .value(Matchers.containsString("ticket 77")))
                .andExpect(jsonPath("$.subscription.providerActions[1].action").value("WORKSPACE_ADMIN_ADDED"));
        // Only administrators get the notice (the subscription section is theirs alone).
        state(planner).andExpect(jsonPath("$.subscription").doesNotExist());
        // Never the link itself.
        assertThat(json(state(admin)).get("subscription").toString()).doesNotContain("token");
        // Another client's administrators see nothing of it.
        var other = createUser(createTenant("Unrelated client").id(), "ADMIN");
        state(other)
                .andExpect(jsonPath("$.subscription.attention.providerActions").value(0));
    }

    // ------------------------------------------------------------------ workspace filters

    @Test
    void theWorkspaceListFiltersByNameCodeEmailAndStatusBeforePaging() throws Exception {
        String marker = "Filter" + id().substring(0, 8);
        String email = "owner-" + id() + "@example.test";
        String first = provision(marker + " Bakery", email);
        String second = provision(marker + " Hardware", id() + "@example.test");
        provision(marker + " Pharmacy", id() + "@example.test");
        command(operator, CONSOLE + "/workspaces/" + second + "/suspend", REASON)
                .andExpect(status().isOk());

        list("limit", "2", "q", marker.toLowerCase())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());
        list("q", marker + " bakery").andExpect(jsonPath("$.rows[*].id").value(Matchers.contains(first)));
        list("q", email.toUpperCase()).andExpect(jsonPath("$.rows[*].id").value(Matchers.contains(first)));
        list("q", first).andExpect(jsonPath("$.rows[*].id").value(Matchers.contains(first)));
        list("status", "SUSPENDED", "q", marker)
                .andExpect(jsonPath("$.rows[*].id").value(Matchers.contains(second)))
                .andExpect(jsonPath("$.nextCursor").isEmpty());
        list("status", "ACTIVE", "limit", "1", "q", marker)
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].status").value("ACTIVE"));
        // Searched as text, never as a LIKE pattern.
        list("q", "%_")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(0));
        list("status", "CLOSED").andExpect(status().isBadRequest());
        list("q", "x".repeat(101)).andExpect(status().isBadRequest());
        // A search's text is in the platform audit entry of the page view.
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE action='WORKSPACES_VIEWED' AND detail LIKE ?",
                        "%status SUSPENDED%"))
                .isPositive();
    }

    // ------------------------------------------------------------------ L1

    @Test
    void snapshotReadsAuditTheirViewsUnderConcurrentWriters() throws Exception {
        String tenant = provision("Concurrent audit " + id(), id() + "@example.test");
        var pool = Executors.newFixedThreadPool(8);
        try {
            var tasks = new ArrayList<Callable<Object>>();
            for (int i = 0; i < 40; i++) {
                int n = i;
                tasks.add(() -> switch (n % 3) {
                    case 0 -> query.workspace(op, tenant);
                    case 1 -> modules.read(op, tenant);
                    default -> {
                        audit.log(op, "TEST_CONCURRENT_AUDIT", tenant, "test", "Concurrent writer " + n);
                        yield n;
                    }
                });
            }
            List<Future<Object>> results = pool.invokeAll(tasks, 2, TimeUnit.MINUTES);
            for (var result : results) assertThat(result.get()).isNotNull();
        } finally {
            pool.shutdownNow();
        }
        var verification = audit.verify();
        assertThat(verification.intact()).isTrue();
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action IN ('WORKSPACE_VIEWED','WORKSPACE_MODULES_VIEWED','TEST_CONCURRENT_AUDIT')",
                        tenant))
                .isEqualTo(40);
    }

    // ------------------------------------------------------------------ L4

    @Test
    void aWorkspaceWithoutInventorySeesNoStockFiguresAndCannotImportOpeningStock() throws Exception {
        var t = createTenant("Base only client");
        var admin = createUser(t.id(), "ADMIN");
        String item = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,?,'Resin','RAW_MATERIAL','kg',10,0)",
                item,
                t.id(),
                "RM-" + item.substring(0, 6));
        openingStock(admin, item, t.rawWarehouse(), "5", "10");
        assertThat(number(query(admin, "/api/items"), "$.items[0].on_hand")).isEqualByComparingTo("5");

        setModules(t.id(), List.of("FINANCE"), 0);
        query(admin, "/api/items")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sku").isNotEmpty())
                .andExpect(jsonPath("$.items[0].on_hand").isEmpty())
                .andExpect(jsonPath("$.items[0].stock_value").isEmpty())
                .andExpect(jsonPath("$.items[0].available").isEmpty());
        query(admin, "/api/items/" + item)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.on_hand").isEmpty())
                .andExpect(jsonPath("$.item.stock_value").isEmpty())
                .andExpect(jsonPath("$.stock.length()").value(0))
                .andExpect(jsonPath("$.movements.length()").value(0));
        query(admin, "/api/items/" + item + "/movements").andExpect(status().isForbidden());
        query(admin, "/api/state?days=7")
                .andExpect(jsonPath("$.metrics.pending_qc").isEmpty())
                .andExpect(jsonPath("$.metrics.active_orders").isEmpty())
                .andExpect(jsonPath("$.metrics.output").isEmpty());

        var csv = Map.of("fileName", "opening.csv", "content", "sku,warehouse,quantity,unit_cost\nRM,Raw,1,1\n");
        command(admin, "/api/admin/imports/opening-stock/validate", csv)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"))
                .andExpect(jsonPath("$.module").value("INVENTORY"));
        command(admin, "/api/admin/imports/Opening_Stock/commit", csv).andExpect(status().isForbidden());
        query(admin, "/api/admin/imports/opening-stock/template").andExpect(status().isForbidden());
        query(admin, "/api/admin/imports/items/template").andExpect(status().isOk());

        // ANALYTICS requires Inventory.
        command(operator, CONSOLE + "/workspaces/" + t.id() + "/modules", body(List.of("ANALYTICS"), 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MODULE_DEPENDENCY"));

        // With Inventory back, the figures return; without Manufacturing the production figures stay empty.
        setModules(t.id(), List.of("INVENTORY", "ANALYTICS"), 1);
        assertThat(number(query(admin, "/api/items"), "$.items[0].on_hand")).isEqualByComparingTo("5");
        query(admin, "/api/items/" + item).andExpect(jsonPath("$.stock").isNotEmpty());
        query(admin, "/api/state?days=7")
                .andExpect(jsonPath("$.metrics.pending_qc").value(0))
                .andExpect(jsonPath("$.metrics.output").isEmpty());
        query(admin, "/api/analytics/operations")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.salesOrders").value(0))
                .andExpect(jsonPath("$.totals.productionPostings").value(0));
    }

    // ------------------------------------------------------------------ helpers

    private String provision(String name, String adminEmail) throws Exception {
        var body = Map.of(
                "name",
                name,
                "currency",
                "LKR",
                "taxRegime",
                "LK",
                "planCode",
                "STANDARD",
                "adminName",
                "Initial administrator",
                "adminEmail",
                adminEmail);
        return str(json(command(operator, CONSOLE + "/workspaces", body).andExpect(status().isOk())), "id");
    }

    private org.springframework.test.web.servlet.ResultActions state(Actor actor) throws Exception {
        return query(actor, "/api/state?days=7").andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions list(String... params) throws Exception {
        var request = get(CONSOLE + "/workspaces").session(operator);
        for (int i = 0; i < params.length; i += 2) request.param(params[i], params[i + 1]);
        return mvc.perform(request);
    }

    private void setModules(String tenant, List<String> chosen, int revision) throws Exception {
        command(operator, CONSOLE + "/workspaces/" + tenant + "/modules", body(chosen, revision))
                .andExpect(status().isOk());
    }

    private static BigDecimal number(org.springframework.test.web.servlet.ResultActions result, String path)
            throws Exception {
        Object value = JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
        return value == null ? null : new BigDecimal(value.toString());
    }

    private static Map<String, Object> body(List<String> chosen, int revision) {
        return Map.of("modules", chosen, "expectedRevision", revision, "reason", "Client asked for this");
    }
}
