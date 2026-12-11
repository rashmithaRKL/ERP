package lk.dexlanka.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V70 (EP-1d) BOM maker-checker: a revision records its author, last editor and approver; the approver must be another
 * person than the author and the last editor (ADMIN included), in the service and by a database CHECK. Revisions with
 * an unknown author (from before V70) can still be approved.
 */
@SuppressWarnings("unchecked")
class BomMakerCheckerTest extends IntegrationTestBase {
    private static final String SELF_APPROVAL = "A different authorized person must approve this BOM revision";

    @Autowired
    CatalogService catalog;

    @Autowired
    BomService boms;

    String t, product, resin;
    Actor admin, planner, planner2;

    @BeforeEach
    void fixture() {
        t = createTenant().id();
        admin = createUser(t, "ADMIN");
        planner = createUser(t, "PLANNER");
        planner2 = createUser(t, "PLANNER");
        product = id();
        resin = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'FG','Bottle','FINISHED_GOOD','pcs',5,0),(?,?,'RM','Resin','RAW_MATERIAL','kg',10,0)",
                product,
                t,
                resin,
                t);
    }

    private String draft(Actor author, String revision) {
        return str(
                catalog.bom(
                        author,
                        new CatalogCommands.Bom(
                                product,
                                revision,
                                bd("100"),
                                bd("1"),
                                List.of(new CatalogCommands.BomLine(resin, bd("2")))),
                        id()),
                "id");
    }

    private Map<String, Object> bom(String id) {
        return row("SELECT * FROM boms WHERE tenant_id=? AND id=?", t, id);
    }

    @Test
    void theAuthorCannotApproveTheirOwnRevision() throws Exception {
        String r1 = draft(planner, "R1");
        assertThat(bom(r1)).containsEntry("created_by", planner.id()).containsEntry("updated_by", planner.id());
        assertThatThrownBy(() -> catalog.approveBom(planner, r1, id())).hasMessageContaining(SELF_APPROVAL);
        command(planner, "/api/boms/" + r1 + "/approve", null).andExpect(status().isConflict());

        // ADMIN is no exception.
        String r2 = draft(admin, "R2");
        command(admin, "/api/boms/" + r2 + "/approve", null).andExpect(status().isConflict());
        assertThat(bom(r2)).containsEntry("status", "DRAFT");

        command(planner2, "/api/boms/" + r1 + "/approve", null).andExpect(status().isOk());
        var approved = bom(r1);
        assertThat(approved)
                .containsEntry("status", "APPROVED")
                .containsEntry("created_by", planner.id())
                .containsEntry("approved_by", planner2.id());
        assertThat(approved.get("approved_at")).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BOM_APPROVED'", t))
                .isEqualTo(1);
    }

    @Test
    void theLastEditorCannotApproveEither() {
        String r1 = draft(planner, "R1");
        boms.updateDraft(
                planner2,
                r1,
                new BomCommands.Draft(bd("100"), bd("0.98"), List.of(new CatalogCommands.BomLine(resin, bd("2.1")))),
                id());
        assertThat(bom(r1)).containsEntry("created_by", planner.id()).containsEntry("updated_by", planner2.id());
        assertThatThrownBy(() -> catalog.approveBom(planner2, r1, id())).hasMessageContaining(SELF_APPROVAL);
        assertThatThrownBy(() -> catalog.approveBom(planner, r1, id())).hasMessageContaining(SELF_APPROVAL);
        catalog.approveBom(admin, r1, id());
        assertThat(bom(r1)).containsEntry("status", "APPROVED").containsEntry("approved_by", admin.id());
    }

    @Test
    void aCopyIsAuthoredByWhoeverCopiedIt() {
        String r1 = draft(planner, "R1");
        catalog.approveBom(planner2, r1, id());
        String r2 = str(boms.copy(planner2, r1, new BomCommands.Copy("R2"), id()), "id");
        assertThat(bom(r2))
                .containsEntry("status", "DRAFT")
                .containsEntry("created_by", planner2.id())
                .containsEntry("updated_by", planner2.id());
        assertThat(bom(r2).get("approved_by")).isNull();
        assertThatThrownBy(() -> catalog.approveBom(planner2, r2, id())).hasMessageContaining(SELF_APPROVAL);
        catalog.approveBom(planner, r2, id());
        assertThat(bom(r2)).containsEntry("approved_by", planner.id());
    }

    @Test
    void theDatabaseRefusesASelfApprovalAndAnUnrecordedOne() {
        String r1 = draft(planner, "R1");
        assertThatThrownBy(() -> update(
                        "UPDATE boms SET status='APPROVED',approved_by=?,approved_at=now() WHERE tenant_id=? AND id=?",
                        planner.id(),
                        t,
                        r1))
                .hasMessageContaining("boms_independent_approver");
        assertThatThrownBy(() -> update(
                        "UPDATE boms SET approved_by=?,approved_at=now() WHERE tenant_id=? AND id=?",
                        planner2.id(),
                        t,
                        r1))
                .hasMessageContaining("boms_approval_recorded");
        assertThatThrownBy(() -> update(
                        "UPDATE boms SET status='APPROVED',approved_by=? WHERE tenant_id=? AND id=?",
                        planner2.id(),
                        t,
                        r1))
                .hasMessageContaining("boms_approval_recorded");
        assertThat(bom(r1)).containsEntry("status", "DRAFT");
    }

    @Test
    void aDraftWithAnUnknownAuthorCanStillBeApproved() {
        // A draft created before V70 (or by a direct insert) has no recorded author.
        String legacy = id();
        update(
                "INSERT INTO boms(id,tenant_id,product_id,revision,status,output_qty) VALUES(?,?,?,'R0','DRAFT',100)",
                legacy,
                t,
                product);
        update("INSERT INTO bom_lines(id,tenant_id,bom_id,item_id,quantity) VALUES(?,?,?,?,2)", id(), t, legacy, resin);
        catalog.approveBom(planner, legacy, id());
        var approved = bom(legacy);
        assertThat(approved).containsEntry("status", "APPROVED").containsEntry("approved_by", planner.id());
        assertThat(approved.get("created_by")).isNull();
    }

    @Test
    void theWorkspaceStateNamesTheAuthorAndTheApprover() throws Exception {
        String r1 = draft(planner, "R1");
        catalog.approveBom(planner2, r1, id());
        String r2 = draft(planner, "R2");
        var state = json(query(planner, "/api/state?days=14").andExpect(status().isOk()));
        var rows = (List<Map<String, Object>>) state.get("boms");
        var approved =
                rows.stream().filter(b -> r1.equals(b.get("id"))).findFirst().orElseThrow();
        assertThat(approved)
                .containsEntry("created_by", planner.id())
                .containsEntry("created_by_name", planner.name())
                .containsEntry("approved_by", planner2.id())
                .containsEntry("approved_by_name", planner2.name());
        assertThat(approved.get("approved_at")).isNotNull();
        var draft =
                rows.stream().filter(b -> r2.equals(b.get("id"))).findFirst().orElseThrow();
        assertThat(draft).containsEntry("created_by_name", planner.name());
        assertThat(draft.get("approved_by_name")).isNull();
    }
}
