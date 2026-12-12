package lk.dexlanka.erp.costing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * V81 variance analysis per manufacturing order with hand-computed expectations. Every scenario checks that the drivers
 * add up exactly to actual − standard cost of good output with a zero unexplained line, and that reading variances (and
 * maintaining standards) leaves the posted actual costing untouched.
 */
class CostingVarianceTest extends CostingTestBase {

    /**
     * The full timed scenario. Standard of BOT from BOM B2 (19 kg resin per 1,000) and routing R1 (10 Blow on BM-1:
     * setup 60 min, run 0.06 min/pc; 20 Pack on PK-1: run 0.03 min/pc), resin at Rs. 90, BM-1 at Rs. 60/h with Rs.
     * 30/h overhead, PK-1 at Rs. 60/h, lot 1,000, no expected scrap: material 0.019 × 90 = 1.71, labour 0.06 + 0.06 +
     * 0.03 = 0.15, overhead 0.03 + 0.03 = 0.06, unit 1.92.
     *
     * <p>The order runs BOM B3 (20 kg resin + 0.5 kg colour per 1,000; colour's standard price Rs. 480) for 1,000 pcs:
     * resin 20 kg at Rs. 100 = 2,000, colour 0.5 kg at Rs. 500 = 250; Blow: 70 min setup + 55 min run, Pack 33 min run;
     * output 950 good + 50 scrap with Rs. 150 labour + Rs. 166 machine. Actual 2,566, standard 950 × 1.92 = 1,824,
     * variance 742:
     *
     * <ul>
     *   <li>resin: price 2,000 − 20 × 90 = 200; usage (20 − 0.019 × 1,000) × 90 = 90; yield 19 × 90 − 950 × 1.71 = 85.5
     *   <li>colour (not in the standard): price 250 − 0.5 × 480 = 10; substitution 0.5 × 480 = 240
     *   <li>rate: 316 − 158 minutes at Rs. 1/min = 158 (Blow 125, Pack 33)
     *   <li>setup efficiency (70 − 60) × 1 = 10; run efficiency Blow (55 − 60) = −5, Pack (33 − 30) = 3
     *   <li>overhead efficiency (10 − 5) × 0.5 = 2.5; overhead spending −125 × 0.5 = −62.5
     *   <li>lot size 60 + 30 − 950 × 0.09 = 4.5; yield Blow 60 + 30 − 950 × 0.09 = 4.5, Pack 30 − 950 × 0.03 = 1.5
     * </ul>
     */
    @Test
    void timedOrderSplitsIntoEveryDriverAndReconcilesExactly() throws Exception {
        String colour = item("COL", "RAW_MATERIAL", "kg", "500");
        openingStock(admin, colour, tenant.rawWarehouse(), "10", "500");
        String r1 = approvedRouting(
                bottle,
                "R1",
                op(10, "Blow", bm1, List.of(), "60", "0.06", "1", null, null, false),
                op(20, "Pack", pk1, List.of(), "0", "0.03", "2", null, null, false));
        String b2 = approvedBom(bottle, "B2", "1000", "1", resin, "19");
        String b3 = approvedBom(bottle, "B3", "1000", "1", resin, "20", colour, "0.5");
        rates(bm1, null, "HOUR", "30");
        approved(planner, purchased(resin, "90", EFFECTIVE));
        approved(planner, purchased(colour, "480", EFFECTIVE));
        String std = approved(planner, manufactured(bottle, b2, r1, "1000", "0", EFFECTIVE));
        var version = costing.standard(planner, std);
        assertThat(dec(version.get("material_cost"))).isEqualByComparingTo("1.71");
        assertThat(dec(version.get("labour_cost"))).isEqualByComparingTo("0.15");
        assertThat(dec(version.get("overhead_cost"))).isEqualByComparingTo("0.06");
        assertThat(dec(version.get("unit_cost"))).isEqualByComparingTo("1.92");

        long entries = count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t);
        String order = released(b3, bm1, "1000");
        int clock = runOperation(operation(order, 10), 0, 70, 55, "950", "50");
        runOperation(operation(order, 20), clock, 0, 33, "950", "0");
        output(order, "950", "50", "150", "166");
        var posted = orderRow(order);
        long entriesAfter = count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t);

        var a = json(query(planner, "/api/costing/variances/orders/" + order).andExpect(status().isOk()));
        assertThat(a.get("analysis")).isEqualTo("COMPLETE");
        assertThat(a.get("standard_id")).isEqualTo(std);
        assertThat(a.get("timed")).isEqualTo(true);
        assertThat(dec(a.get("actual_cost"))).isEqualByComparingTo("2566");
        assertThat(dec(a.get("standard_cost"))).isEqualByComparingTo("1824");
        assertThat(dec(a.get("variance"))).isEqualByComparingTo("742");
        assertThat(dec(a.get("variance_pct"))).isEqualByComparingTo("40.68");
        assertThat(a.get("favourable")).isEqualTo(false);
        var types = byType(a);
        assertThat(dec(types.get("MATERIAL_PRICE"))).isEqualByComparingTo("210");
        assertThat(dec(types.get("MATERIAL_USAGE"))).isEqualByComparingTo("90");
        assertThat(dec(types.get("SUBSTITUTION"))).isEqualByComparingTo("240");
        assertThat(dec(types.get("LABOUR_RATE"))).isEqualByComparingTo("158");
        assertThat(dec(types.get("SETUP_EFFICIENCY"))).isEqualByComparingTo("10");
        assertThat(dec(types.get("RUN_EFFICIENCY"))).isEqualByComparingTo("-2");
        assertThat(dec(types.get("OVERHEAD_EFFICIENCY"))).isEqualByComparingTo("2.5");
        assertThat(dec(types.get("OVERHEAD_SPENDING"))).isEqualByComparingTo("-62.5");
        assertThat(dec(types.get("LOT_SIZE"))).isEqualByComparingTo("4.5");
        assertThat(dec(types.get("YIELD"))).isEqualByComparingTo("91.5");
        assertThat(dec(types.get("UNEXPLAINED"))).isEqualByComparingTo("0");
        BigDecimal sum = types.values().stream().map(v -> dec(v)).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(sum).isEqualByComparingTo(dec(a.get("actual_cost")).subtract(dec(a.get("standard_cost"))));

        var materials = list(a, "materials").stream().collect(Collectors.toMap(m -> (String) m.get("sku"), m -> m));
        var res = materials.get("RES");
        assertThat(dec(res.get("price_variance"))).isEqualByComparingTo("200");
        assertThat(dec(res.get("usage_variance"))).isEqualByComparingTo("90");
        assertThat(dec(res.get("yield_variance"))).isEqualByComparingTo("85.5");
        assertThat(dec(res.get("standard_quantity"))).isEqualByComparingTo("19");
        var col = materials.get("COL");
        assertThat(col.get("in_standard")).isEqualTo(false);
        assertThat(dec(col.get("price_variance"))).isEqualByComparingTo("10");
        assertThat(dec(col.get("substitution_variance"))).isEqualByComparingTo("240");

        var ops = list(a, "operations").stream()
                .collect(Collectors.toMap(o -> ((Number) o.get("seq")).intValue(), o -> o));
        var blow = ops.get(10);
        assertThat(dec(blow.get("actual_setup_minutes"))).isEqualByComparingTo("70");
        assertThat(dec(blow.get("actual_run_minutes"))).isEqualByComparingTo("55");
        assertThat(dec(blow.get("rate_variance"))).isEqualByComparingTo("125");
        assertThat(dec(blow.get("setup_efficiency"))).isEqualByComparingTo("10");
        assertThat(dec(blow.get("run_efficiency"))).isEqualByComparingTo("-5");
        assertThat(dec(blow.get("overhead_efficiency"))).isEqualByComparingTo("2.5");
        assertThat(dec(blow.get("overhead_spending"))).isEqualByComparingTo("-62.5");
        assertThat(dec(blow.get("lot_size_variance"))).isEqualByComparingTo("4.5");
        assertThat(dec(blow.get("yield_variance"))).isEqualByComparingTo("4.5");
        var pack = ops.get(20);
        assertThat(dec(pack.get("rate_variance"))).isEqualByComparingTo("33");
        assertThat(dec(pack.get("run_efficiency"))).isEqualByComparingTo("3");
        assertThat(dec(pack.get("yield_variance"))).isEqualByComparingTo("1.5");

        // The actual costing is exactly what manufacturing posted, and reading variances posted nothing.
        assertThat(dec(posted.get("material_cost"))).isEqualByComparingTo("2250");
        assertThat(dec(posted.get("conversion_cost"))).isEqualByComparingTo("316");
        assertThat(dec(posted.get("finished_cost")).add(dec(posted.get("scrap_cost"))))
                .isEqualByComparingTo("2566");
        assertThat(dec(posted.get("wip_cost"))).isEqualByComparingTo("0");
        costing.rollup(planner, "type", new CostingQuery.Filter(null, null, null, null, null, null, false, null));
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t))
                .isEqualTo(entriesAfter);
        assertThat(entriesAfter).isGreaterThan(entries);
        assertThat(orderRow(order)).isEqualTo(posted);
    }

    /**
     * An order without a routing and without time logs, still in progress: resin standard Rs. 90, CUP standard from
     * BOM C1 (10 kg resin per 100): unit 0.1 × 90 = 9. 100 cups issued (10 kg at Rs. 100 = 1,000), 40 good so far with
     * Rs. 50 conversion: standard 40 × 9 = 360, actual 1,050; price 1,000 − 900 = 100, usage (10 − 0.1 × 40) × 90 =
     * 540 (the whole order's material is issued), conversion (untimed, no standard minutes) 50 as a rate/spending
     * variance.
     */
    @Test
    void partialOrderWithoutTimeLogsIsLabelledAndReconciles() throws Exception {
        String cup = item("CUP", "FINISHED_GOOD", "pcs", "12");
        String c1 = approvedBom(cup, "C1", "100", "1", resin, "10");
        approved(planner, purchased(resin, "90", EFFECTIVE));
        approved(planner, manufactured(cup, c1, null, null, null, EFFECTIVE));
        String order = released(c1, bm2, "100");
        mo.transition(operator, order, "start", id());
        output(order, "40", "0", "30", "20");

        // EP-1a: VIEWER reads the analysis without any amount (COST group), at any depth.
        var masked =
                json(query(viewer, "/api/costing/variances/orders/" + order).andExpect(status().isOk()));
        assertThat(masked.get("analysis")).isEqualTo("PARTIAL");
        assertThat(masked).doesNotContainKeys("standard_cost", "actual_cost", "variance", "by_type");
        for (String part : List.of("materials", "operations"))
            for (var row : list(masked, part))
                assertThat(row)
                        .as(part)
                        .doesNotContainKeys(
                                "standard_price",
                                "actual_price",
                                "price_variance",
                                "usage_variance",
                                "rate_variance",
                                "setup_efficiency",
                                "run_efficiency",
                                "rate",
                                "variance",
                                "amount");
        var a = json(query(planner, "/api/costing/variances/orders/" + order).andExpect(status().isOk()));
        assertThat(a.get("analysis")).isEqualTo("PARTIAL");
        assertThat(a.get("partial")).isEqualTo(true);
        assertThat(a.get("timed")).isEqualTo(false);
        assertThat(dec(a.get("standard_cost"))).isEqualByComparingTo("360");
        assertThat(dec(a.get("variance"))).isEqualByComparingTo("690");
        var types = byType(a);
        assertThat(dec(types.get("MATERIAL_PRICE"))).isEqualByComparingTo("100");
        assertThat(dec(types.get("MATERIAL_USAGE"))).isEqualByComparingTo("540");
        assertThat(dec(types.get("LABOUR_RATE"))).isEqualByComparingTo("50");
        assertThat(dec(types.get("YIELD"))).isEqualByComparingTo("0");
        assertThat(dec(types.get("UNEXPLAINED"))).isEqualByComparingTo("0");

        // The default register lists completed orders only; the in-progress scope lists this one.
        var completed = json(query(planner, "/api/costing/variances/orders").andExpect(status().isOk()));
        assertThat(list(completed, "items")).extracting(r -> r.get("id")).doesNotContain(order);
        var inProgress = json(query(planner, "/api/costing/variances/orders?scope=in_progress")
                .andExpect(status().isOk()));
        assertThat(list(inProgress, "items")).extracting(r -> r.get("id")).contains(order);
    }

    /**
     * Expected scrap in the standard: CUP with 20 % scrap costs 10 ÷ 0.8 = 12.5 per good cup. 90 good + 10 scrap of a
     * 100-cup order beats the 20 % allowance (resin at its Rs. 100 standard: 12.5 per good cup): yield = 0.1 × 100 × 100 − 90 × 12.5 = −125 (favourable).
     */
    @Test
    void scrapBelowTheStandardAllowanceIsAFavourableYieldVariance() throws Exception {
        String cup = item("CUP", "FINISHED_GOOD", "pcs", "12");
        String c1 = approvedBom(cup, "C1", "100", "1", resin, "10");
        approved(planner, purchased(resin, "100", EFFECTIVE));
        String std = approved(planner, manufactured(cup, c1, null, "100", "20", EFFECTIVE));
        assertThat(dec(costing.standard(planner, std).get("unit_cost"))).isEqualByComparingTo("12.5");
        String order = released(c1, bm2, "100");
        mo.transition(operator, order, "start", id());
        output(order, "90", "10", "0", "0");
        var a = json(query(finance(), "/api/costing/variances/orders/" + order).andExpect(status().isOk()));
        // Resin Rs. 100 = its standard: no price variance; 100 cups' material at standard = 1,000; standard of 90 good
        // = 90 × 12.5 = 1,125.
        assertThat(dec(a.get("standard_cost"))).isEqualByComparingTo("1125");
        assertThat(dec(a.get("variance"))).isEqualByComparingTo("-125");
        assertThat(a.get("favourable")).isEqualTo(true);
        var types = byType(a);
        assertThat(dec(types.get("MATERIAL_PRICE"))).isEqualByComparingTo("0");
        assertThat(dec(types.get("MATERIAL_USAGE"))).isEqualByComparingTo("0");
        assertThat(dec(types.get("YIELD"))).isEqualByComparingTo("-125");
        assertThat(dec(types.get("UNEXPLAINED"))).isEqualByComparingTo("0");
    }

    /**
     * The standard in effect on the order's start date is used: v1 (Rs. 90 resin, effective 40 days ago) for an order
     * started 20 days ago, v2 (Rs. 120, effective 10 days ago) for today's order; an order started before any standard
     * has none.
     */
    @Test
    void theStandardInEffectOnTheStartDateApplies() throws Exception {
        String cup = item("CUP", "FINISHED_GOOD", "pcs", "12");
        String c1 = approvedBom(cup, "C1", "100", "1", resin, "10");
        approved(planner, purchased(resin, "90", EFFECTIVE.minusDays(30)));
        String v1 = approved(planner, manufactured(cup, c1, null, null, null, EFFECTIVE.minusDays(30)));
        approved(planner, purchased(resin, "120", EFFECTIVE));
        String v2 = approved(planner, manufactured(cup, c1, null, null, null, EFFECTIVE));
        assertThat(costing.standard(planner, v1).get("status")).isEqualTo("SUPERSEDED");

        String old = completedCup(c1, 20);
        String fresh = completedCup(c1, 0);
        String ancient = completedCup(c1, 60);
        var a1 = costing.order(planner, old);
        var a2 = costing.order(planner, fresh);
        assertThat(a1.get("standard_id")).isEqualTo(v1);
        assertThat(dec(a1.get("standard_cost"))).isEqualByComparingTo("900");
        assertThat(a2.get("standard_id")).isEqualTo(v2);
        assertThat(dec(a2.get("standard_cost"))).isEqualByComparingTo("1200");
        var none = costing.order(planner, ancient);
        assertThat(none.get("analysis")).isEqualTo("NO_STANDARD");
        assertThat(none.get("has_standard")).isEqualTo(false);
        assertThat(none.get("variance")).isNull();
        assertThat(dec(none.get("actual_cost"))).isEqualByComparingTo("1000");
    }

    @Test
    void anOrderWithoutOutputHasNoAnalysisAndAnotherTenantsOrderIsNotFound() throws Exception {
        String order = releasedOrder("100", bm1, "NORMAL");
        var a = json(query(planner, "/api/costing/variances/orders/" + order).andExpect(status().isOk()));
        assertThat(a.get("analysis")).isEqualTo("NO_OUTPUT");
        var other = createTenant();
        var foreign = createUser(other.id(), "PLANNER");
        query(foreign, "/api/costing/variances/orders/" + order).andExpect(status().isNotFound());
    }

    /** A completed CUP order of 100 (no routing) started {@code daysAgo} days ago. */
    private String completedCup(String bom, int daysAgo) {
        String order = released(bom, bm2, "100");
        mo.transition(operator, order, "start", id());
        output(order, "100", "0", "0", "0");
        update(
                "UPDATE manufacturing_orders SET started_at=now()-make_interval(days => ?) WHERE tenant_id=? AND id=?",
                daysAgo,
                t,
                order);
        return order;
    }

    private lk.dexlanka.erp.platform.Actor finance() {
        return createUser(t, "FINANCE");
    }
}
