package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lk.dexlanka.erp.backdating.BackdatingCommands;
import lk.dexlanka.erp.backdating.BackdatingQuery;
import lk.dexlanka.erp.backdating.BackdatingService;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class BackdatingPosTest extends PosTestSupport {
    @Autowired
    BackdatingService service;

    @Autowired
    BackdatingQuery approvals;

    private static final String REQUESTS = "/api/backdating/requests";
    private static final PosCommands.ReviewSession REVIEW = new PosCommands.ReviewSession("Checked the count", null);

    private String reviewShift(int amount) throws Exception {
        command(admin, "/api/backdating/settings", new BackdatingCommands.Settings(true, 0))
                .andExpect(status().isOk());
        String id = id();
        update(
                """
             INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,status,business_date,opening_float,
                counted_by,counted_at,expected_cash,counted_cash,variance,cash_destination)
             VALUES(?,?,'PREVIOUS',?,?,'REVIEW',?,?,?,now(),?,?,0,'CASH')
             """,
                id,
                t.id(),
                register,
                cashier.id(),
                Store.today().minusDays(1),
                amount,
                cashier.id(),
                amount,
                amount);
        return id;
    }

    private BackdatingCommands.Request ask(String id) {
        return new BackdatingCommands.Request(
                "POS_SESSION_CLOSE", id, Store.today().minusDays(1).toString(), "Late review");
    }

    @Test
    void zeroMovementDoesNotNeedOrUseAnApproval() throws Exception {
        String id = reviewShift(0);
        String request = str(ok(manager, REQUESTS, ask(id)), "id");
        ok(finance, REQUESTS + "/" + request + "/approve", null);
        command(manager, "/api/pos/sessions/" + id + "/review", REVIEW)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.close_entry_id").isEmpty());
        assertThat(row("SELECT status FROM backdating_approvals WHERE id=?", request))
                .containsEntry("status", "APPROVED");
    }

    @Test
    void registerScopeAppliesToRequestsReplayListsStateAndDecisions() throws Exception {
        String id = reviewShift(100);
        String key = id();
        String review = "/api/pos/sessions/" + id + "/review";
        command(manager, review, REVIEW)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subjectId").value(id));
        String request = str(json(command(manager, REQUESTS, ask(id), key).andExpect(status().isOk())), "id");
        String approve = REQUESTS + "/" + request + "/approve";
        update("UPDATE users SET warehouse_scoped=true WHERE id IN (?,?)", manager.id(), finance.id());
        // The inventory-only route guard applies first. The underlying services also protect the register.
        command(manager, REQUESTS, ask(id), key)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
        assertThatThrownBy(() -> service.request(manager, ask(id), key)).hasMessageContaining("404");
        assertThatThrownBy(() -> service.request(manager, ask(id), id())).hasMessageContaining("404");
        assertThat(approvals.requests(manager, null, false, 50, null)).containsEntry("items", List.of());
        assertThat(approvals.requests(finance, null, false, 50, null)).containsEntry("items", List.of());
        assertThatThrownBy(() -> service.approve(finance, request, id())).hasMessageContaining("404");
        update("UPDATE users SET warehouse_scoped=false WHERE id IN (?,?)", manager.id(), finance.id());
        query(finance, "/api/state?days=14")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backdating.awaiting_approval").value(1));
        command(finance, approve, null).andExpect(status().isOk());
        command(manager, review, REVIEW)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.close_entry_id").isNotEmpty());
        assertThat(row("SELECT status,used_reference FROM backdating_approvals WHERE id=?", request))
                .containsEntry("status", "USED")
                .containsEntry("used_reference", "PREVIOUS");
    }
}
