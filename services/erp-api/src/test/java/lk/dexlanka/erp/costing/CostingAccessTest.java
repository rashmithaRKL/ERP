package lk.dexlanka.erp.costing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V81 roll-ups against the register, the audited CSV, the {@code costing} state key, and who may read and act: ADMIN,
 * FINANCE and PLANNER act, VIEWER reads, other roles, scoped sessions and other tenants are refused.
 */
class CostingAccessTest extends CostingTestBase {

    /**
     * Three completed orders on two products and two work centers with standards, one without: every roll-up's groups
     * add up to its totals, and the totals equal the register's sums of standard cost and variance.
     */
    @Test
    void rollupsAddUpToTheRegister() throws Exception {
        String cup = item("CUP", "FINISHED_GOOD", "pcs", "12");
        String lid = item("LID", "FINISHED_GOOD", "pcs", "3");
        String mug = item("MUG", "FINISHED_GOOD", "pcs", "30");
        String c1 = approvedBom(cup, "C1", "100", "1", resin, "10");
        String l1 = approvedBom(lid, "L1", "100", "1", resin, "3");
        String m1 = approvedBom(mug, "M1", "100", "1", resin, "8");
        approved(planner, purchased(resin, "90", EFFECTIVE));
        approved(planner, manufactured(cup, c1, null, null, "5", EFFECTIVE));
        approved(planner, manufactured(lid, l1, null, null, null, EFFECTIVE));
        complete(c1, bm1, "100", "93", "7", "40", "25");
        complete(c1, bm2, "100", "98", "2", "10", "5");
        complete(l1, bm2, "200", "200", "0", "7", "0");
        String noStandard = complete(m1, bm1, "100", "100", "0", "0", "0");

        // EP-1a: VIEWER reads the register without the money (COST group); efficiencies and percentages stay.
        var masked = list(
                json(query(viewer, "/api/costing/variances/orders?scope=all&limit=200")
                        .andExpect(status().isOk())),
                "items");
        assertThat(masked).hasSize(4);
        for (var r : masked)
            assertThat(r)
                    .containsKeys("id", "number", "has_standard")
                    .doesNotContainKeys(
                            "variance",
                            "standard_cost",
                            "actual_cost",
                            "standard_unit_cost",
                            "by_type",
                            "material_cost");
        assertThat(masked).anyMatch(r -> r.containsKey("variance_pct"));
        var register = list(
                json(query(planner, "/api/costing/variances/orders?scope=all&limit=200")
                        .andExpect(status().isOk())),
                "items");
        assertThat(register).hasSize(4);
        var none = register.stream()
                .filter(r -> noStandard.equals(r.get("id")))
                .findFirst()
                .orElseThrow();
        assertThat(none.get("has_standard")).isEqualTo(false);
        BigDecimal std = BigDecimal.ZERO, variance = BigDecimal.ZERO;
        for (var r : register) {
            if (!Boolean.TRUE.equals(r.get("has_standard"))) continue;
            std = std.add(dec(r.get("standard_cost")));
            variance = variance.add(dec(r.get("variance")));
            assertThat(dec(byType(r).get("UNEXPLAINED"))).isEqualByComparingTo("0");
        }
        assertThat(variance.signum()).isNotZero();

        for (String groupBy : List.of("month", "product", "workCenter", "type")) {
            var rollup = json(query(finance(), "/api/costing/variances/rollup?scope=all&groupBy=" + groupBy)
                    .andExpect(status().isOk()));
            var totals = map(rollup, "totals");
            assertThat(dec(totals.get("standard"))).as(groupBy).isEqualByComparingTo(std);
            assertThat(dec(totals.get("variance"))).as(groupBy).isEqualByComparingTo(variance);
            assertThat(totals.get("orders")).isEqualTo(3);
            assertThat(rollup.get("no_standard_orders")).isEqualTo(1);
            BigDecimal gv = BigDecimal.ZERO, gs = BigDecimal.ZERO;
            for (var g : list(rollup, "items")) {
                gv = gv.add(dec(g.get("variance")));
                gs = gs.add(dec(g.get("standard")));
            }
            assertThat(gv).as(groupBy + " variance").isEqualByComparingTo(variance);
            if (!groupBy.equals("type"))
                assertThat(gs).as(groupBy + " standard").isEqualByComparingTo(std);
        }
        var products = list(
                json(query(planner, "/api/costing/variances/rollup?scope=all&groupBy=product")
                        .andExpect(status().isOk())),
                "items");
        assertThat(products).hasSize(2);
        assertThat(list(products.getFirst(), "top_drivers")).isNotEmpty();

        // Drill-down from a group: the register filtered by product lists exactly the group's orders.
        var cupOrders = list(
                json(query(planner, "/api/costing/variances/orders?scope=all&productId=" + cup)
                        .andExpect(status().isOk())),
                "items");
        var cupGroup = products.stream()
                .filter(g -> cup.equals(g.get("key")))
                .findFirst()
                .orElseThrow();
        assertThat(cupOrders).hasSize((Integer) cupGroup.get("orders"));
        assertThat(cupOrders.stream().map(r -> dec(r.get("variance"))).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(dec(cupGroup.get("variance")));

        // Keyset paging walks the register once.
        var first = json(query(planner, "/api/costing/variances/orders?scope=all&limit=3")
                .andExpect(status().isOk()));
        assertThat(list(first, "items")).hasSize(3);
        var second = json(query(planner, "/api/costing/variances/orders?scope=all&limit=3&before=" + first.get("next"))
                .andExpect(status().isOk()));
        assertThat(list(second, "items")).hasSize(1);
        assertThat(second.get("next")).isEqualTo("");
    }

    @Test
    void exportIsAuditedAndTheStateKeyFlagsOrdersAndMissingStandards() throws Exception {
        String cup = item("CUP", "FINISHED_GOOD", "pcs", "12");
        String c1 = approvedBom(cup, "C1", "100", "1", resin, "10");
        approved(planner, purchased(resin, "90", EFFECTIVE));
        approved(planner, manufactured(cup, c1, null, null, null, EFFECTIVE));
        String order = complete(c1, bm1, "100", "100", "0", "0", "0"); // 1,000 actual against 900: +11.11 %

        var csv = query(viewer, "/api/costing/variances/orders/export?scope=all")
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(csv.lines().toList()).hasSize(2);
        // EP-1a: the CSV leaves the money columns out for VIEWER, as the JSON register does.
        assertThat(csv)
                .startsWith("\"Order\",\"SKU\"")
                .contains("\"Variance %\"")
                .doesNotContain("\"MATERIAL_PRICE\"", "\"Actual cost\"", "\"Variance\",");
        var full = query(planner, "/api/costing/variances/orders/export?scope=all")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(full).contains("\"MATERIAL_PRICE\"", "\"Actual cost\"", "\"Variance\",");
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='COST_VARIANCES_EXPORTED'", t))
                .isEqualTo(2);
        query(createUser(t, "SALES"), "/api/costing/variances/orders/export").andExpect(status().isForbidden());

        var state = json(query(viewer, "/api/state?days=7").andExpect(status().isOk()));
        var costing = map(state, "costing");
        assertThat(costing.get("completed_orders")).isEqualTo(1);
        assertThat(costing.get("unfavourable_orders")).isEqualTo(1);
        assertThat(list(costing, "unfavourable").getFirst().get("id")).isEqualTo(order);
        // EP-1a: the amount is left out for VIEWER; the percentage stays.
        assertThat(list(costing, "unfavourable").getFirst())
                .doesNotContainKey("variance")
                .containsKey("variance_pct");
        assertThat(list(
                                map(json(query(planner, "/api/state?days=7").andExpect(status().isOk())), "costing"),
                                "unfavourable")
                        .getFirst())
                .containsKey("variance");
        // BOT has an approved BOM and no standard; CUP has one.
        assertThat(costing.get("items_without_standard")).isEqualTo(1);
        var operatorState = json(query(operator, "/api/state?days=7").andExpect(status().isOk()));
        assertThat(operatorState).doesNotContainKey("costing");
    }

    @Test
    void rolesScopedSessionsAndOtherTenants() throws Exception {
        String draft = str(standards.create(planner, purchased(resin, "90", EFFECTIVE), id()), "id");
        // VIEWER reads but never acts; FINANCE and ADMIN act like PLANNER.
        query(viewer, "/api/costing/standards/" + draft).andExpect(status().isOk());
        command(viewer, "/api/costing/standards/" + draft + "/approve", null).andExpect(status().isForbidden());
        command(viewer, "/api/costing/work-centers/" + bm1, new CostingCommands.Rates(null, "NONE", null))
                .andExpect(status().isForbidden());
        for (String role : List.of("WAREHOUSE", "OPERATOR", "QUALITY", "SALES", "MAINTENANCE")) {
            var actor = createUser(t, role);
            query(actor, "/api/costing/standards").andExpect(status().isForbidden());
            query(actor, "/api/costing/variances/rollup").andExpect(status().isForbidden());
            command(actor, "/api/costing/standards", purchased(bottle, "1", EFFECTIVE))
                    .andExpect(status().isForbidden());
        }
        command(finance(), "/api/costing/work-centers/" + bm1, new CostingCommands.Rates(bd("70"), "NONE", null))
                .andExpect(status().isOk());
        command(admin, "/api/costing/standards/" + draft + "/approve", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.approved_by").value(admin.id()));

        // Another tenant sees nothing of ours.
        var other = createTenant();
        var foreign = createUser(other.id(), "ADMIN");
        query(foreign, "/api/costing/standards/" + draft).andExpect(status().isNotFound());
        command(foreign, "/api/costing/standards", purchased(resin, "1", EFFECTIVE))
                .andExpect(status().isNotFound());
        assertThat(list(json(query(foreign, "/api/costing/standards").andExpect(status().isOk())), "items"))
                .isEmpty();

        // A warehouse-scoped session never reaches costing.
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, planner.id());
        query(planner, "/api/costing/standards")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
        query(planner, "/api/costing/variances/orders")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
    }

    /** A released, started and completed order (no routing); returns its id. */
    private String complete(String bom, String machine, String qty, String good, String scrap, String l, String m) {
        String order = released(bom, machine, qty);
        mo.transition(operator, order, "start", id());
        output(order, good, scrap, l, m);
        return order;
    }

    private lk.dexlanka.erp.platform.Actor finance() {
        return createUser(t, "FINANCE");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> m, String key) {
        return (Map<String, Object>) m.get(key);
    }
}
