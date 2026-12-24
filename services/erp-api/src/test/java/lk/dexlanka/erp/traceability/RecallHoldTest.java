package lk.dexlanka.erp.traceability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.inventory.InventoryCommands;
import lk.dexlanka.erp.manufacturing.ManufacturingCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.quality.NcrCommands;
import lk.dexlanka.erp.quality.QualityCommands;
import lk.dexlanka.erp.sales.SalesCommands;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * V70 (EP-1d) recall holds: containment puts every affected lot on hold whatever its quality status; while the hold
 * stands, QC release, NCR settlement, rework, reservation, issue, transfer and dispatch refuse the lot; a quality user
 * releases a lot from the recall with a note; the recall closes only when every affected lot with stock has a
 * disposition, and closing ends the holds still standing.
 */
class RecallHoldTest extends TraceTestSupport {
    private static final String TODAY = LocalDate.now(ZoneId.of("Asia/Colombo")).toString();

    private String approvedOrder(String bom, String qty) {
        String order = str(
                mo.create(
                        planner,
                        new ManufacturingCommands.Manufacture(
                                bom,
                                machine,
                                null,
                                bd(qty),
                                "NORMAL",
                                LocalDate.now().plusDays(3).toString()),
                        id()),
                "id");
        mo.transition(planner2, order, "approve", id());
        return order;
    }

    /** {@link #produce} without the final inspection: the output lot stays in quarantine, its inspection pending. */
    private String[] produceUninspected(String bom, String qty) {
        String order = approvedOrder(bom, qty);
        mo.transition(warehouse, order, "reserve", id());
        mo.transition(warehouse, order, "issue", id());
        mo.transition(operator, order, "start", id());
        mo.complete(
                operator, order, new ManufacturingCommands.Complete(bd(qty), bd("0"), bd("0"), bd("0"), "Run"), id());
        String lot = str(
                row("SELECT id FROM lots WHERE tenant_id=? AND source_type='MANUFACTURING' AND source_id=?", t, order),
                "id");
        return new String[] {order, lot};
    }

    private String productionNcr(String lot, String qty) {
        return str(
                ncrs.raise(
                        qa,
                        new NcrCommands.Raise(
                                "PRODUCTION", "MINOR", "VIS", "Scuffs", "Scuffed", "", null, lot, bd(qty), null, null),
                        id()),
                "id");
    }

    private Map<String, Object> open(String suspect) throws Exception {
        return json(command(
                        qa,
                        "/api/recalls",
                        new RecallCommands.Open(
                                "Contaminated resin",
                                "Supplier reported metal contamination in the resin batch",
                                "CRITICAL",
                                "FORWARD",
                                "LOTS",
                                List.of(suspect),
                                null,
                                null,
                                null,
                                null,
                                "CONT",
                                null))
                .andExpect(status().isOk()));
    }

    private Map<String, Object> contain(String recall) throws Exception {
        return json(command(qa, "/api/recalls/" + recall + "/contain", null).andExpect(status().isOk()));
    }

    private ResultActions release(Actor actor, String recall, String lot, String note, String key) throws Exception {
        return command(actor, "/api/recalls/" + recall + "/lots/" + lot + "/release", Map.of("note", note), key);
    }

    private Map<String, Object> detail(String recall) throws Exception {
        return json(query(viewer, "/api/recalls/" + recall).andExpect(status().isOk()));
    }

    private static Map<String, Object> lotRow(Map<String, Object> detail, String lot) {
        return list(detail.get("lots")).stream()
                .filter(l -> lot.equals(l.get("lot_id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Lot " + lot + " not affected: " + detail.get("lots")));
    }

    private Map<String, Object> hold(String recall, String lot) {
        return row("SELECT * FROM recall_holds WHERE tenant_id=? AND recall_id=? AND lot_id=?", t, recall, lot);
    }

    private void scrapRecallNcrs(String recall) {
        for (var ncr : rows(
                "SELECT n.id,n.quantity FROM ncrs n JOIN recall_lots x ON x.tenant_id=n.tenant_id AND x.ncr_id=n.id WHERE x.tenant_id=? AND x.recall_id=? AND x.containment='HELD'",
                t,
                recall))
            ncrs.disposition(
                    qa,
                    str(ncr, "id"),
                    new NcrCommands.Disposition("SCRAP", dec(ncr.get("quantity")), "Recalled stock destroyed", null),
                    id());
    }

    @Test
    void aPassedInspectionKeepsTheLotHeldUntilTheRecallReleasesIt() throws Exception {
        var receipt = purchasedResin("100");
        var preforms = produceUninspected(preformBom, "1000");
        assertThat(lotStatus(preforms[1])).isEqualTo("QUARANTINE");

        var opened = open(receipt[1]);
        String recall = str(opened, "id");
        String number = str(opened, "number");
        // Nothing is on hold before containment.
        release(qa, recall, preforms[1], "Too early", id()).andExpect(status().isConflict());
        var contained = contain(recall);
        assertThat(contained)
                .containsEntry("heldLots", 1)
                .containsEntry("skippedLots", 1)
                .containsEntry("recallHolds", 2);
        assertThat(lotRow(detail(recall), preforms[1]))
                .containsEntry("containment", "ALREADY_HELD")
                .containsEntry("hold_status", "HELD")
                .containsEntry("hold_active", true);

        // The final inspection passes, but the recall keeps the lot in quarantine.
        String inspection = str(
                row("SELECT id FROM inspections WHERE tenant_id=? AND lot_id=? AND status='PENDING'", t, preforms[1]),
                "id");
        var inspected = quality.inspect(qa, inspection, new QualityCommands.Inspect("PASSED", "Dimensions ok"), id());
        assertThat(inspected).containsEntry("status", "PASSED").containsEntry("recallHold", number);
        assertThat(row("SELECT status FROM inspections WHERE tenant_id=? AND id=?", t, inspection))
                .containsEntry("status", "PASSED");
        assertThat(lotStatus(preforms[1])).isEqualTo("QUARANTINE");
        assertThat(row(
                        "SELECT detail FROM audit_events WHERE tenant_id=? AND action='QC_PASSED' AND reference=?",
                        t,
                        preforms[1]))
                .satisfies(r -> assertThat(str(r, "detail")).endsWith("lot stays on hold for recall " + number));
        String bottles = approvedOrder(bottleBom, "100");
        assertThatThrownBy(() -> mo.transition(warehouse, bottles, "reserve", id()))
                .hasMessageContaining("Insufficient released stock");

        // Releasing it from the recall: quality only, own tenant, with a note.
        command(viewer, "/api/recalls/" + recall + "/lots/" + preforms[1] + "/release", Map.of("note", "x"))
                .andExpect(status().isForbidden());
        command(warehouse, "/api/recalls/" + recall + "/lots/" + preforms[1] + "/release", Map.of("note", "x"))
                .andExpect(status().isForbidden());
        Actor stranger = createUser(createTenant("Other").id(), "QUALITY");
        release(stranger, recall, preforms[1], "Not mine", id()).andExpect(status().isNotFound());
        release(qa, recall, preforms[1], "  ", id()).andExpect(status().isBadRequest());
        release(qa, recall, id(), "No such lot", id()).andExpect(status().isNotFound());

        String key = id();
        var released = json(release(qa, recall, preforms[1], "Lab confirmed the preforms are clean", key)
                .andExpect(status().isOk()));
        assertThat(released)
                .containsEntry("status", "RELEASED")
                .containsEntry("lotStatus", "RELEASED")
                .containsEntry("unsettledLots", 1); // the resin lot under its RECALL NCR
        assertThat(released.get("stillHeldBy")).isNull();
        assertThat(lotStatus(preforms[1])).isEqualTo("RELEASED");
        assertThat(TenantContext.call(t, () -> RecallHolds.holdingRecall(s, t, preforms[1])))
                .isNull();
        assertThat(hold(recall, preforms[1]))
                .containsEntry("status", "RELEASED")
                .containsEntry("released_by", qa.id())
                .containsEntry("release_note", "Lab confirmed the preforms are clean");
        var lot = lotRow(detail(recall), preforms[1]);
        assertThat(lot).containsEntry("hold_status", "RELEASED").containsEntry("hold_active", false);
        assertThat(lot.get("released_by_name")).isEqualTo(qa.name());

        // A retry replays; a second release is refused; the audit trail has one entry.
        assertThat(json(release(qa, recall, preforms[1], "Lab confirmed the preforms are clean", key)
                                .andExpect(status().isOk()))
                        .get("status"))
                .isEqualTo("RELEASED");
        release(qa, recall, preforms[1], "Again", id()).andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='RECALL_LOT_RELEASED'", t))
                .isEqualTo(1);

        // The released lot can be reserved again; the resin lot is still held by the recall.
        mo.transition(warehouse, bottles, "reserve", id());
        assertThat(rows("SELECT lot_id FROM reservations WHERE tenant_id=? AND order_id=?", t, bottles))
                .extracting(r -> r.get("lot_id"))
                .containsOnly(preforms[1]);
        assertThat(TenantContext.call(t, () -> RecallHolds.holdingRecall(s, t, receipt[1])))
                .isEqualTo(number);
    }

    @Test
    void ncrDecisionsOnAHeldLotWaitForTheRecallAndReworkIsRefused() throws Exception {
        var receipt = purchasedResin("100");
        produce(preformBom, "1000");
        var bottles = produce(bottleBom, "300");
        String production = productionNcr(bottles[1], "10");
        var opened = open(receipt[1]);
        String recall = str(opened, "id");
        contain(recall);

        assertThatThrownBy(() -> ncrs.disposition(
                        qa,
                        production,
                        new NcrCommands.Disposition("REWORK", bd("10"), "Polish", "Polish the scuffs"),
                        id()))
                .hasMessageContaining("is on hold for recall " + opened.get("number"))
                .hasMessageContaining("reworked");

        // The scrap is recorded and the NCR settles, but the lot stays in quarantine while the recall holds it.
        ncrs.disposition(
                qa,
                production,
                new NcrCommands.Disposition("SCRAP", bd("10"), "Scuffed bottles destroyed", null),
                id());
        assertThat(row("SELECT status FROM ncrs WHERE tenant_id=? AND id=?", t, production))
                .containsEntry("status", "DISPOSITIONED");
        assertThat(onHand(bottles[1])).isEqualByComparingTo("290");
        assertThat(lotStatus(bottles[1])).isEqualTo("QUARANTINE");

        // Released from the recall, the deferred decision takes effect.
        var released = json(
                release(qa, recall, bottles[1], "Bottles tested clean", id()).andExpect(status().isOk()));
        assertThat(released).containsEntry("lotStatus", "RELEASED");
        assertThat(lotStatus(bottles[1])).isEqualTo("RELEASED");
    }

    @Test
    void dispatchTransferReservationAndIssueRefuseALotOnRecallHold() throws Exception {
        var receipt = purchasedResin("100");
        var preforms = produce(preformBom, "1000"); // 20 kg of resin
        var bottles = produce(bottleBom, "400"); // 400 preforms
        String store = secondFinishedWarehouse();
        // Prepared before the recall: a transfer draft, a confirmed sales order and a bottle order with preforms.
        String draft = str(
                transfers.create(
                        warehouse,
                        new InventoryCommands.Transfer(
                                finished, store, "", List.of(new InventoryCommands.TransferLine(bottles[1], bd("50")))),
                        id()),
                "id");
        String so = str(
                sales.create(
                        salesRep,
                        new lk.dexlanka.erp.sales.SalesCommands.Order(
                                customerA,
                                "CR-H1",
                                LocalDate.now().plusDays(5).toString(),
                                "",
                                List.of(new SalesCommands.Line(null, bottle, bd("100"), bd("20"), null))),
                        id()),
                "id");
        sales.confirm(salesRep, so, id());
        String line = str(row("SELECT id FROM sales_order_lines WHERE tenant_id=? AND sales_order_id=?", t, so), "id");
        String bottleOrder = approvedOrder(bottleBom, "100");
        mo.transition(warehouse, bottleOrder, "reserve", id());

        var opened = open(receipt[1]);
        String recall = str(opened, "id");
        String held = "is on hold for recall " + opened.get("number");
        assertThat(contain(recall)).containsEntry("heldLots", 3).containsEntry("recallHolds", 3);
        // Lots a pre-V70 quality decision released again: only the recall hold stands in their way.
        update(
                "UPDATE lots SET status='RELEASED' WHERE tenant_id=? AND id IN (?,?,?)",
                t,
                receipt[1],
                preforms[1],
                bottles[1]);

        var dispatch =
                new SalesCommands.DispatchLine("DN-H1", List.of(new SalesCommands.Allocation(bottles[1], bd("100"))));
        command(warehouse, "/api/sales/orders/" + so + "/lines/" + line + "/dispatch", dispatch)
                .andExpect(status().isConflict());
        assertThatThrownBy(() -> sales.dispatchLine(warehouse, so, line, dispatch, id()))
                .hasMessageContaining(held)
                .hasMessageContaining("dispatched");
        assertThat(count("SELECT COUNT(*) FROM deliveries WHERE tenant_id=? AND sales_order_id=?", t, so))
                .isZero();

        assertThatThrownBy(() -> transfers.create(
                        warehouse,
                        new InventoryCommands.Transfer(
                                finished, store, "", List.of(new InventoryCommands.TransferLine(bottles[1], bd("10")))),
                        id()))
                .hasMessageContaining(held)
                .hasMessageContaining("transferred");
        assertThatThrownBy(() -> transfers.post(warehouse, draft, id())).hasMessageContaining(held);
        assertThat(row("SELECT status FROM stock_transfers WHERE tenant_id=? AND id=?", t, draft))
                .containsEntry("status", "DRAFT");

        assertThatThrownBy(() -> mo.transition(warehouse, bottleOrder, "issue", id()))
                .hasMessageContaining(held)
                .hasMessageContaining("issued");
        assertThat(onHand(preforms[1])).isEqualByComparingTo("600");

        // Reservation skips held lots: nothing else is in stock …
        String preformOrder = approvedOrder(preformBom, "1000");
        assertThatThrownBy(() -> mo.transition(warehouse, preformOrder, "reserve", id()))
                .hasMessageContaining("Insufficient released stock");
        // … and a lot received after the recall is reserved although the held lot is older.
        String fresh = purchasedResin("50")[1];
        mo.transition(warehouse, preformOrder, "reserve", id());
        assertThat(rows("SELECT lot_id FROM reservations WHERE tenant_id=? AND order_id=?", t, preformOrder))
                .extracting(r -> r.get("lot_id"))
                .containsOnly(fresh);
        assertThat(onHand(bottles[1])).isEqualByComparingTo("400");
    }

    @Test
    void aQuarantinedLotCanNeitherBeReservedNorIssued() {
        var receipt = purchasedResin("100");
        String reserved = approvedOrder(preformBom, "1000");
        mo.transition(warehouse, reserved, "reserve", id());
        ncrs.raise(
                qa,
                new NcrCommands.Raise(
                        "INTERNAL",
                        "MAJOR",
                        "VIS",
                        "Wet resin",
                        "Moisture found",
                        "",
                        null,
                        receipt[1],
                        bd("10"),
                        null,
                        null),
                id());
        assertThat(lotStatus(receipt[1])).isEqualTo("QUARANTINE");

        assertThatThrownBy(() -> mo.transition(warehouse, reserved, "issue", id()))
                .hasMessageContaining("held by quality control");
        String next = approvedOrder(preformBom, "1000");
        assertThatThrownBy(() -> mo.transition(warehouse, next, "reserve", id()))
                .hasMessageContaining("Insufficient released stock");
        assertThat(count("SELECT COUNT(*) FROM reservations WHERE tenant_id=? AND order_id=?", t, next))
                .isZero();
        assertThat(onHand(receipt[1])).isEqualByComparingTo("100");
    }

    @Test
    void closingNeedsADispositionOfEveryAffectedLotIncludingOnesAlreadyHeld() throws Exception {
        var receipt = purchasedResin("100");
        var preforms = produce(preformBom, "1000");
        var bottles = produce(bottleBom, "300");
        sell(customerA, bottles[1], "50", "DN-HC");
        productionNcr(bottles[1], "10");
        var opened = open(receipt[1]);
        String recall = str(opened, "id");
        assertThat(contain(recall))
                .containsEntry("heldLots", 2)
                .containsEntry("skippedLots", 1)
                .containsEntry("recallHolds", 3);
        command(
                        qa,
                        "/api/recalls/" + recall + "/customers/" + customerA + "/notify",
                        Map.of("notifiedOn", TODAY, "contact", "Buyer by phone", "notes", ""))
                .andExpect(status().isOk());

        // Every RECALL NCR scrapped: the bottles held before containment still need a decision.
        scrapRecallNcrs(recall);
        assertThat(map(detail(recall).get("closeCheck")))
                .containsEntry("pendingCustomers", 0)
                .containsEntry("unsettledLots", 1);
        assertThat(lotRow(detail(recall), receipt[1])).containsEntry("hold_active", false);
        command(qa, "/api/recalls/" + recall + "/close", Map.of("note", "Done")).andExpect(status().isConflict());

        var released = json(release(qa, recall, bottles[1], "Bottles were filled before the resin arrived", id())
                .andExpect(status().isOk()));
        // Released from the recall, but its own production NCR still holds it.
        assertThat(released).containsEntry("unsettledLots", 0).containsEntry("lotStatus", "QUARANTINE");
        var closed = json(command(qa, "/api/recalls/" + recall + "/close", Map.of("note", "All settled"))
                .andExpect(status().isOk()));
        assertThat(closed).containsEntry("status", "CLOSED").containsEntry("override", false);

        assertThat(hold(recall, bottles[1])).containsEntry("status", "RELEASED");
        for (String lot : List.of(receipt[1], preforms[1]))
            assertThat(hold(recall, lot))
                    .containsEntry("status", "ENDED")
                    .containsEntry("released_by", qa.id())
                    .containsEntry("release_note", "Recall closed");
        assertThat(count(
                        "SELECT COUNT(*) FROM recall_holds WHERE tenant_id=? AND recall_id=? AND status='HELD'",
                        t,
                        recall))
                .isZero();
        assertThatThrownBy(() -> update(
                        "UPDATE recall_holds SET release_note='Changed' WHERE tenant_id=? AND recall_id=? AND lot_id=?",
                        t,
                        recall,
                        receipt[1]))
                .hasMessageContaining("already ended");
    }

    @Test
    void anOverrideCloseEndsTheHoldsAndLetsDeferredDecisionsTakeEffect() throws Exception {
        var receipt = purchasedResin("100");
        produce(preformBom, "1000");
        var bottles = produce(bottleBom, "300");
        String production = productionNcr(bottles[1], "10");
        String recall = str(open(receipt[1]), "id");
        contain(recall);
        ncrs.disposition(
                qa,
                production,
                new NcrCommands.Disposition("SCRAP", bd("10"), "Scuffed bottles destroyed", null),
                id());
        assertThat(lotStatus(bottles[1])).isEqualTo("QUARANTINE");

        var closed = json(command(
                        qa2,
                        "/api/recalls/" + recall + "/close",
                        Map.of("note", "Supplier withdrew the notice", "overrideReason", "False alarm from supplier"))
                .andExpect(status().isOk()));
        assertThat(closed).containsEntry("override", true);
        assertThat(rows("SELECT * FROM recall_holds WHERE tenant_id=? AND recall_id=?", t, recall))
                .hasSize(3)
                .allSatisfy(h -> assertThat(h)
                        .containsEntry("status", "ENDED")
                        .containsEntry("released_by", qa2.id())
                        .containsEntry("release_note", "Recall closed by override"));
        // The scrap decided under the hold now releases the bottles; the resin and preforms keep their RECALL NCRs.
        assertThat(lotStatus(bottles[1])).isEqualTo("RELEASED");
        assertThat(lotStatus(receipt[1])).isEqualTo("QUARANTINE");
        assertThat(TenantContext.call(t, () -> RecallHolds.holdingRecall(s, t, receipt[1])))
                .isNull();
    }

    @Test
    void theDatabaseGuardsRecallHolds() throws Exception {
        var receipt = purchasedResin("100");
        produce(preformBom, "1000");
        String recall = str(open(receipt[1]), "id");
        contain(recall);

        assertThatThrownBy(() -> update("DELETE FROM recall_holds WHERE tenant_id=? AND recall_id=?", t, recall))
                .hasMessageContaining("cannot be deleted");
        assertThatThrownBy(() -> update(
                        "INSERT INTO recall_holds(tenant_id,recall_id,lot_id) VALUES(?,?,?)", t, recall, receipt[1]))
                .hasMessageContaining("places its holds when it is contained");
        assertThatThrownBy(() -> update(
                        "UPDATE recall_holds SET held_at=held_at-interval '1 day' WHERE tenant_id=? AND recall_id=?",
                        t,
                        recall))
                .hasMessageContaining("keeps its recall, lot and start");
        assertThatThrownBy(() ->
                        update("UPDATE recall_holds SET release_note='x' WHERE tenant_id=? AND recall_id=?", t, recall))
                .hasMessageContaining("changes only by ending it");
        assertThatThrownBy(() -> update(
                        "UPDATE recall_holds SET status='RELEASED',released_by=?,released_at=now(),release_note=' ' WHERE tenant_id=? AND recall_id=? AND lot_id=?",
                        qa.id(),
                        t,
                        recall,
                        receipt[1]))
                .hasMessageContaining("check constraint");
        assertThat(count(
                        "SELECT COUNT(*) FROM recall_holds WHERE tenant_id=? AND recall_id=? AND status='HELD'",
                        t,
                        recall))
                .isEqualTo(2);
    }
}
