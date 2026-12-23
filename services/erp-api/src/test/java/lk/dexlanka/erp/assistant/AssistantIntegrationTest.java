package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

@TestPropertySource(properties = "app.assistant.openrouter-api-key=")
class AssistantIntegrationTest extends IntegrationTestBase {
    private static final String BASE = "/api/assistant";
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void hasLocalHelpWithoutAKeyAndRequiresTheUsualSessionAndCsrf() throws Exception {
        var viewer = createUser(createTenant().id(), "VIEWER");
        mvc.perform(get(BASE + "/settings")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/settings").with(as(viewer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.openRouter").value(false));
        mvc.perform(post(BASE + "/ask")
                        .with(as(viewer))
                        .contentType("application/json")
                        .content("{\"question\":\"Where do I check stock?\"}"))
                .andExpect(status().isForbidden());
        ask(viewer, "Where do I check stock?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sources[0].path").value("/inventory?tab=lots"))
                .andExpect(jsonPath("$.explanation").isEmpty());
        ask(viewer, " ").andExpect(status().isBadRequest());
    }

    @Test
    void projectsVisibleStockOnlyAndRejectsTheUnreviewedWarehouseWorkspace() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var foreign = createTenant();
        stock(tenant, admin, "Fictional Resin", "9", "37.26");
        stock(foreign, createUser(foreign.id(), "ADMIN"), "Fictional Resin", "197", "42.03");

        var answer = ask(admin, "Stock for Fictional Resin")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("DATA"))
                .andExpect(jsonPath("$.summary").value(containsString("Fictional Resin")))
                .andExpect(jsonPath("$.summary").value(containsString("9 kg on hand in all warehouses")))
                .andExpect(jsonPath("$.facts[?(@.label=='On hand')].value").value(hasItem("9 kg")))
                .andExpect(jsonPath("$.facts[?(@.label=='Warehouse')].value").value(hasItem("All warehouses")))
                .andExpect(jsonPath("$.sources[0].path").value("/inventory?tab=lots"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(answer).doesNotContain("197", "37.26", "42.03");

        ask(admin, "What about Fictional Resin?", "Stock for unsupplied SKU")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextQuestion").value("Stock on hand of fictional resin"))
                .andExpect(jsonPath("$.summary").value(containsString("9 kg on hand")));

        var scoped = createUser(tenant.id(), "WAREHOUSE");
        update("UPDATE users SET warehouse_scoped=true WHERE id=?", scoped.id());
        ask(scoped, "Stock for Fictional Resin").andExpect(status().isForbidden());
    }

    @Test
    void analyticsHonorsTheRoleAndUsesTheCanonicalPeriod() throws Exception {
        var tenant = createTenant();
        var operator = createUser(tenant.id(), "OPERATOR");
        ask(operator, "Operations this week")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facts.length()").value(0))
                .andExpect(jsonPath("$.sources[0].path").value("/"));

        var planner = createUser(tenant.id(), "PLANNER");
        var today = Store.today();
        ask(planner, "Operations on " + today)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facts[1].label").value("Production postings"))
                .andExpect(jsonPath("$.facts[1].value").value("0"))
                .andExpect(jsonPath("$.sources[0].path").value("/analytics?from=" + today + "&to=" + today));
        ask(planner, "Compare production postings for " + today)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facts[1].value").value("0 (previous period 0)"))
                .andExpect(jsonPath("$.sources[1].label").value("Previous period"));

        ask(planner, "What changed in production this week?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facts[1].value").value("0 (previous period 0)"))
                .andExpect(jsonPath("$.sources[1].label").value("Previous period"));

        ask(planner, "What about yesterday?", "Operations today")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sources[0].path")
                        .value("/analytics?from=" + today.minusDays(1) + "&to=" + today.minusDays(1)));

        String coreOnly = id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Core only',ARRAY[]::text[])",
                coreOnly,
                "CORE_" + coreOnly.substring(0, 8).toUpperCase(java.util.Locale.ROOT));
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason)
                VALUES(?,?,?,platform_business_date(),'Test module entitlement')
                """, id(), tenant.id(), coreOnly);
        ask(planner, "Operations this week")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facts.length()").value(0))
                .andExpect(jsonPath("$.sources[0].path").value("/"));

        assertThat(AssistantEvidence.range("operations last week", LocalDate.of(2026, 12, 9)))
                .isEqualTo(new AssistantEvidence.Range(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 6)));
    }

    @Test
    void proposesACountWithoutStartingItAndReusesTheAuthorizedInventoryCommand() throws Exception {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var viewer = createUser(tenant.id(), "VIEWER");
        stock(tenant, admin, "Countable resin", "9", "37.26");
        ask(viewer, "Start a cycle count")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.action").isEmpty());
        ask(admin, "Start a cycle count")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.action").value("START_CYCLE_COUNT"))
                .andExpect(jsonPath("$.explanation").isEmpty());
        ask(admin, "Can you show me the steps?", "Start a cycle count")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[0]").value("Open Inventory and choose the Counts tab."))
                .andExpect(jsonPath("$.action").isEmpty());
        assertThat(count("SELECT COUNT(*) FROM stock_counts WHERE tenant_id=?", tenant.id()))
                .isZero();

        String command = json.writeValueAsString(Map.of("warehouseId", tenant.rawWarehouse(), "blind", true));
        String key = id();
        mvc.perform(post("/api/inventory/counts")
                        .with(as(viewer))
                        .with(csrf())
                        .header("Idempotency-Key", key)
                        .contentType("application/json")
                        .content(command))
                .andExpect(status().isForbidden());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/inventory/counts")
                            .with(as(admin))
                            .with(csrf())
                            .header("Idempotency-Key", key)
                            .contentType("application/json")
                            .content(command))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COUNTING"))
                    .andExpect(jsonPath("$.lines").value(1));
        }
        assertThat(count("SELECT COUNT(*) FROM stock_counts WHERE tenant_id=?", tenant.id()))
                .isOne();
    }

    @Test
    void viewerAskingAboutPurchaseAndStockCostsGetsNoCostFigure() throws Exception {
        // EP-1a: the assistant inherits the read gating and the cost and value table.
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var viewer = createUser(tenant.id(), "VIEWER");
        stock(tenant, admin, "Fictional Pigment", "9", "37.26");
        String item =
                str(row("SELECT id FROM items WHERE tenant_id=? AND name='Fictional Pigment'", tenant.id()), "id");
        String supplier = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Pigment supplier','SUPPLIER')",
                supplier,
                tenant.id());
        mvc.perform(post("/api/purchases")
                        .with(as(admin))
                        .with(csrf())
                        .header("Idempotency-Key", id())
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "supplierId",
                                supplier,
                                "itemId",
                                item,
                                "quantity",
                                7,
                                "unitCost",
                                41.17,
                                "dueDate",
                                LocalDate.now().plusDays(3).toString()))))
                .andExpect(status().isOk());

        for (String question : List.of(
                "What did we pay for Fictional Pigment on purchase orders?",
                "Purchase cost of Fictional Pigment",
                "Unit cost and stock value of Fictional Pigment",
                "Stock for Fictional Pigment")) {
            String answer = ask(viewer, question)
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            assertThat(answer)
                    .as(question)
                    .doesNotContain("37.26", "335.34", "41.17", "288.19", "unit_cost", "value_amount", "/purchasing");
        }
    }

    private ResultActions ask(Actor actor, String question) throws Exception {
        return ask(actor, question, "");
    }

    private ResultActions ask(Actor actor, String question, String context) throws Exception {
        return mvc.perform(post(BASE + "/ask")
                .with(as(actor))
                .with(csrf())
                .contentType("application/json")
                .content(json.writeValueAsString(Map.of("question", question, "contextQuestion", context))));
    }

    private String stock(TestTenant tenant, Actor admin, String name, String amount, String cost) {
        String item = id();
        update("""
                INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost)
                VALUES(?,?,?,?,'RAW_MATERIAL','kg',?)
                """, item, tenant.id(), "RESIN-" + item.substring(0, 8), name, bd(cost));
        return openingStock(admin, item, tenant.rawWarehouse(), amount, cost);
    }
}
