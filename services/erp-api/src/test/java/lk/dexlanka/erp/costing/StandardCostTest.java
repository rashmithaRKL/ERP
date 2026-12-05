package lk.dexlanka.erp.costing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/** V51 standard cost versions: multi-level roll-up with yield, scrap and overhead, lifecycle and effective dates. */
class StandardCostTest extends CostingTestBase {

    /**
     * PRE (semi-finished, BOM 40 kg resin per 1,000 at 80 % yield: 0.05 kg each) has no standard and is rolled up from
     * its BOM at the resin standard of Rs. 110: 5.5. CAP has none either: its item standard cost Rs. 2. BOT2 (BOM: one PRE
     * and one CAP per bottle) with routing 10 on BM-1 (setup 30 min, run 0.5 min) and 20 on PK-1 (run 0.25 min), BM-1
     * at a standard Rs. 120/h with Rs. 30/h overhead, PK-1 at its Rs. 60/h with 50 % overhead, lot 200, 20 % scrap:
     *
     * <ul>
     *   <li>material (5.5 + 2) ÷ 0.8 = 9.375
     *   <li>labour 30 × 2 ÷ 200 = 0.3 + 0.5 × 2 ÷ 0.8 = 1.25 + 0.25 × 1 ÷ 0.8 = 0.3125 → 1.8625
     *   <li>overhead 30 × 0.5 ÷ 200 = 0.075 + 0.5 × 0.5 ÷ 0.8 = 0.3125 + 0.25 × 0.5 ÷ 0.8 = 0.15625 → 0.54375
     *   <li>unit 11.78125
     * </ul>
     *
     * Once PRE has its own approved standard (5.5), a dearer resin standard (Rs. 200) no longer changes BOT2: the
     * component's approved standard is used, not a new roll-up (which would give 10).
     */
    @Test
    void multiLevelRollupWithYieldScrapRatesAndOverhead() {
        String pre = item("PRE", "SEMI_FINISHED", "pcs", "4");
        String cap = item("CAP", "PACKAGING", "pcs", "2");
        String bot2 = item("BOT2", "FINISHED_GOOD", "pcs", "15");
        String preBom = approvedBom(pre, "P1", "1000", "0.8", resin, "40");
        String botBom = approvedBom(bot2, "T1", "100", "1", pre, "100", cap, "100");
        String routing = approvedRouting(
                bot2,
                "R1",
                op(10, "Blow", bm1, List.of(), "30", "0.5", "1", null, null, false),
                op(20, "Pack", pk1, List.of(), "0", "0.25", "1", null, null, false));
        rates(bm1, "120", "HOUR", "30");
        rates(pk1, null, "PERCENT", "50");
        approved(planner, purchased(resin, "110", EFFECTIVE));

        var draft = standards.create(planner, manufactured(bot2, botBom, routing, "200", "20", EFFECTIVE), id());
        assertThat(draft.get("status")).isEqualTo("DRAFT");
        assertThat(dec(draft.get("material_cost"))).isEqualByComparingTo("9.375");
        assertThat(dec(draft.get("labour_cost"))).isEqualByComparingTo("1.8625");
        assertThat(dec(draft.get("overhead_cost"))).isEqualByComparingTo("0.54375");
        assertThat(dec(draft.get("unit_cost"))).isEqualByComparingTo("11.78125");
        var lines = lines(draft);
        assertThat(dec(lines.get("PRE").get("price"))).isEqualByComparingTo("5.5");
        assertThat(lines.get("PRE").get("price_source")).isEqualTo("ROLLUP");
        assertThat(dec(lines.get("PRE").get("cost_per_unit"))).isEqualByComparingTo("6.875");
        assertThat(lines.get("CAP").get("price_source")).isEqualTo("ITEM_STANDARD");
        assertThat(dec(lines.get("SETUP 10").get("cost_per_unit"))).isEqualByComparingTo("0.3");
        assertThat(dec(lines.get("SETUP 10").get("overhead_per_unit"))).isEqualByComparingTo("0.075");
        assertThat(dec(lines.get("RUN 20").get("overhead_per_hour"))).isEqualByComparingTo("30");
        assertThat(dec(lines.get("RUN 20").get("overhead_per_unit"))).isEqualByComparingTo("0.15625");
        @SuppressWarnings("unchecked")
        var warnings = (List<String>) draft.get("warnings");
        assertThat(warnings).anyMatch(w -> w.startsWith("PRE has no approved standard"));
        assertThat(warnings).anyMatch(w -> w.startsWith("CAP has no approved standard price"));

        String preStd = approved(planner, manufactured(pre, preBom, null, null, null, EFFECTIVE));
        assertThat(dec(costing.standard(planner, preStd).get("unit_cost"))).isEqualByComparingTo("5.5");
        approved(planner, purchased(resin, "200", EFFECTIVE));
        var again = standards.update(
                planner,
                str(draft, "id"),
                manufactured(bot2, botBom, routing, "200", "20", EFFECTIVE),
                id());
        var after = lines(again);
        assertThat(after.get("PRE").get("price_source")).isEqualTo("STANDARD");
        assertThat(after.get("PRE").get("source_version_id")).isEqualTo(preStd);
        assertThat(dec(again.get("unit_cost"))).isEqualByComparingTo("11.78125");
    }

    @Test
    void lifecycleEffectiveDatesImmutabilityAndProposals() throws Exception {
        var v1 = standards.create(planner, purchased(resin, "100", EFFECTIVE.minusDays(30)), id());
        String id1 = str(v1, "id");
        // One draft per item.
        command(planner, "/api/costing/standards", purchased(resin, "101", EFFECTIVE))
                .andExpect(status().isConflict());
        var edited = standards.update(planner, id1, purchased(resin, "105", EFFECTIVE.minusDays(30)), id());
        assertThat(dec(edited.get("unit_cost"))).isEqualByComparingTo("105");
        var finance = createUser(t, "FINANCE");
        standards.approve(finance, id1, id());
        assertThat(costing.standard(viewer, id1).get("status")).isEqualTo("APPROVED");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('STANDARD_COST_CREATED','STANDARD_COST_UPDATED','STANDARD_COST_APPROVED') AND reference=?",
                        t,
                        str(v1, "number")))
                .isEqualTo(3);

        // An approved version is immutable, in the database too.
        assertThatThrownBy(() -> update("UPDATE standard_cost_versions SET unit_cost=1 WHERE tenant_id=? AND id=?", t, id1))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM standard_cost_versions WHERE tenant_id=? AND id=?", t, id1))
                .hasMessageContaining("never deleted");
        command(planner, "/api/costing/standards/" + id1, purchased(resin, "1", EFFECTIVE.minusDays(30)))
                .andExpect(status().isConflict());

        String id2 = approved(planner, purchased(resin, "120", EFFECTIVE));
        var first = costing.standard(planner, id1);
        assertThat(first.get("status")).isEqualTo("SUPERSEDED");
        assertThat(first.get("superseded_by")).isEqualTo(id2);
        // A version may not slip in before the latest approved one.
        String late = str(standards.create(planner, purchased(resin, "99", EFFECTIVE.minusDays(5)), id()), "id");
        command(planner, "/api/costing/standards/" + late + "/approve", null).andExpect(status().isConflict());
        command(planner, "/api/costing/standards/" + late + "/cancel", Map.of("reason", "Wrong date"))
                .andExpect(status().isOk());
        command(planner, "/api/costing/standards/" + late + "/cancel", Map.of()).andExpect(status().isConflict());

        // Effective-date selection.
        assertThat(inEffect(EFFECTIVE.minusDays(31))).isNull();
        assertThat(inEffect(EFFECTIVE.minusDays(30))).isEqualTo(id1);
        assertThat(inEffect(EFFECTIVE.minusDays(1))).isEqualTo(id1);
        assertThat(inEffect(EFFECTIVE)).isEqualTo(id2);

        // Price proposals: no approved purchase yet; the opening stock averages Rs. 100.
        var proposal = costing.proposal(planner, resin);
        assertThat(proposal.get("last_purchase_price")).isNull();
        assertThat(dec(proposal.get("average_cost"))).isEqualByComparingTo("100");
        assertThat(proposal.get("kind")).isEqualTo("PURCHASED");
        var avg = new CostingCommands.Standard(
                resin, "PURCHASED", EFFECTIVE.plusDays(1).toString(), null, null, null, null, "AVERAGE", null, "");
        assertThat(dec(standards.create(planner, avg, id()).get("unit_cost"))).isEqualByComparingTo("100");
        String cap = item("CAP", "PACKAGING", "pcs", "2");
        var last = new CostingCommands.Standard(
                cap, "PURCHASED", EFFECTIVE.toString(), null, null, null, null, "LAST_PURCHASE", null, "");
        command(planner, "/api/costing/standards", last).andExpect(status().isConflict());
        // A manufactured standard needs a finished or semi-finished item with an approved BOM.
        command(planner, "/api/costing/standards", manufactured(cap, null, null, null, null, EFFECTIVE))
                .andExpect(status().isConflict());
        assertThat(costing.proposal(planner, bottle).get("kind")).isEqualTo("MANUFACTURED");
    }

    @Test
    void retriesAreIdempotentAndKeysCannotBeReused() throws Exception {
        var body = purchased(resin, "100", EFFECTIVE);
        var first = json(command(planner, "/api/costing/standards", body, "costing-key-1").andExpect(status().isOk()));
        var again = json(command(planner, "/api/costing/standards", body, "costing-key-1").andExpect(status().isOk()));
        assertThat(again.get("id")).isEqualTo(first.get("id"));
        assertThat(count("SELECT COUNT(*) FROM standard_cost_versions WHERE tenant_id=?", t)).isEqualTo(1);
        command(planner, "/api/costing/standards", purchased(resin, "101", EFFECTIVE), "costing-key-1")
                .andExpect(status().isConflict());
        String path = "/api/costing/standards/" + first.get("id") + "/approve";
        command(planner, path, null, "costing-approve-1").andExpect(status().isOk());
        command(planner, path, null, "costing-approve-1").andExpect(status().isOk());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='STANDARD_COST_APPROVED'",
                        t))
                .isEqualTo(1);
    }

    @Test
    void workCenterRatesAreValidatedAndAudited() throws Exception {
        command(planner, "/api/costing/work-centers/" + bm1, new CostingCommands.Rates(null, "NONE", bd("5")))
                .andExpect(status().isConflict());
        command(planner, "/api/costing/work-centers/" + bm1, new CostingCommands.Rates(null, "PERCENT", bd("1001")))
                .andExpect(status().isConflict());
        var r = json(command(
                        planner,
                        "/api/costing/work-centers/" + bm1,
                        new CostingCommands.Rates(bd("75"), "PERCENT", bd("20")))
                .andExpect(status().isOk()));
        assertThat(dec(r.get("rate"))).isEqualByComparingTo("75");
        assertThat(dec(r.get("overhead_per_hour"))).isEqualByComparingTo("15");
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='COSTING_RATES_UPDATED'", t))
                .isEqualTo(1);
        var other = createTenant();
        Actor foreign = createUser(other.id(), "PLANNER");
        command(foreign, "/api/costing/work-centers/" + bm1, new CostingCommands.Rates(null, "NONE", null))
                .andExpect(status().isNotFound());
    }

    private String inEffect(java.time.LocalDate on) {
        var rows = rows(
                "SELECT id FROM standard_cost_versions WHERE tenant_id=? AND item_id=? AND status IN ('APPROVED','SUPERSEDED') AND effective_from<=? ORDER BY effective_from DESC,approved_at DESC LIMIT 1",
                t,
                resin,
                on);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    /** Breakdown lines by SKU (materials) or "SETUP 10" / "RUN 20" (operations). */
    private static Map<String, Map<String, Object>> lines(Map<String, Object> version) {
        return list(version, "lines").stream()
                .collect(Collectors.toMap(
                        l -> "MATERIAL".equals(l.get("element"))
                                ? (String) l.get("sku")
                                : l.get("element") + " " + l.get("operation_seq"),
                        l -> l));
    }

