package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/**
 * V46 access: refunds and write-offs are FINANCE and ADMIN only (SALES included among the refused roles, reads too),
 * another tenant's refunds, write-offs, receipts and invoices are not found, the FINANCE module gates the endpoints and
 * the {@code receivables_settlement} state key, which only ADMIN and FINANCE see.
 */
class SettlementAccessTest extends ReceivablesFixture {
    static final String REFUNDS = "/api/receivables/refunds";
    static final String WRITE_OFFS = "/api/receivables/write-offs";

    /** A posted 1,180.00 invoice dated {@code days} back. */
    String invoice(String customerId, int days) {
        return posted(customerId, today.minusDays(days), charge("Tooling " + id(), "1", "1000", null));
    }

    SettlementCommands.Refund refund(String receiptId, String amount) {
        return new SettlementCommands.Refund(
                receiptId, today.toString(), bd(amount), "BANK_TRANSFER", null, "RF-" + id().substring(0, 8), null);
    }

    SettlementCommands.WriteOff writeOff(String invoiceId, String amount) {
        return new SettlementCommands.WriteOff(invoiceId, today.toString(), bd(amount), "Uncollectable balance");
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> settlement(lk.dexlanka.erp.platform.Actor who) throws Exception {
        return (Map<String, Object>) json(query(who, "/api/state")).get("receivables_settlement");
    }

    @Test
    void onlyFinanceAndAdminSeeOrActOnRefundsAndWriteOffs() throws Exception {
        String inv = invoice(customer, 5);
        String rct = str(receive(customer, today.minusDays(1), "100", List.of()), "id");
        String rfd = str(json(command(finance, REFUNDS, refund(rct, "10")).andExpect(status().isOk())), "id");
        String wo = str(json(command(finance, WRITE_OFFS, writeOff(inv, "5")).andExpect(status().isOk())), "id");
        var reads = List.of(
                REFUNDS,
                REFUNDS + "?status=reversed&customerId=" + customer,
                REFUNDS + "/" + rfd,
                REFUNDS + "/export",
                WRITE_OFFS,
                WRITE_OFFS + "?status=mine",
                WRITE_OFFS + "/" + wo,
                WRITE_OFFS + "/export",
                WRITE_OFFS + "/policy",
                WRITE_OFFS + "/small-balances?maxAmount=10");
        for (var role : List.of("ADMIN", "FINANCE")) {
            Actor who = createUser(t, role);
            for (var path : reads) query(who, path).andExpect(status().isOk());
        }
        for (var role : List.of("SALES", "PLANNER", "WAREHOUSE", "OPERATOR", "QUALITY", "VIEWER", "MAINTENANCE")) {
            Actor who = createUser(t, role);
            for (var path : reads) query(who, path).andExpect(status().isForbidden());
            command(who, REFUNDS, refund(rct, "1")).andExpect(status().isForbidden());
            command(
                            who,
                            REFUNDS + "/" + rfd + "/reverse",
                            new ReceivablesCommands.Reverse(today.toString(), "Not mine"))
                    .andExpect(status().isForbidden());
            command(who, WRITE_OFFS, writeOff(inv, "1")).andExpect(status().isForbidden());
            command(who, WRITE_OFFS + "/" + wo, writeOff(inv, "1")).andExpect(status().isForbidden());
            for (var action : List.of("submit", "approve"))
                command(who, WRITE_OFFS + "/" + wo + "/" + action, null).andExpect(status().isForbidden());
            for (var action : List.of("return", "cancel"))
                command(who, WRITE_OFFS + "/" + wo + "/" + action, new ReceivablesCommands.Reason("Not my job"))
                        .andExpect(status().isForbidden());
            command(
                            who,
                            WRITE_OFFS + "/" + wo + "/reverse",
                            new ReceivablesCommands.Reverse(today.toString(), "Not my job"))
                    .andExpect(status().isForbidden());
            command(
                            who,
                            WRITE_OFFS + "/small-balances",
                            new SettlementCommands.SmallBalances(
                                    bd("10"), today.toString(), "Small balances", null, null))
                    .andExpect(status().isForbidden());
        }
        // Nothing changed for the refused roles; ADMIN acts like FINANCE.
        assertThat(count("SELECT COUNT(*) FROM customer_refunds WHERE tenant_id=?", t))
                .isEqualTo(1);
        assertThat(str(row("SELECT status FROM customer_write_offs WHERE tenant_id=? AND id=?", t, wo), "status"))
                .isEqualTo("DRAFT");
        command(admin, WRITE_OFFS + "/" + wo + "/submit", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
        command(
                        admin,
                        REFUNDS + "/" + rfd + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Bank returned it"))
                .andExpect(status().isOk());
    }

    @Test
    void anotherTenantsDocumentsAreNotFound() throws Exception {
        String inv = invoice(customer, 5);
        String rct = str(receive(customer, today.minusDays(1), "100", List.of()), "id");
        String rfd = str(json(command(finance, REFUNDS, refund(rct, "10")).andExpect(status().isOk())), "id");
        String wo = str(json(command(finance, WRITE_OFFS, writeOff(inv, "5")).andExpect(status().isOk())), "id");
        var stranger = createTenant("Another company");
        Actor theirs = createUser(stranger.id(), "FINANCE");
        Actor theirAdmin = createUser(stranger.id(), "ADMIN");
        query(theirs, REFUNDS + "/" + rfd).andExpect(status().isNotFound());
        query(theirs, WRITE_OFFS + "/" + wo).andExpect(status().isNotFound());
        command(theirs, REFUNDS, refund(rct, "1")).andExpect(status().isNotFound());
        command(theirs, REFUNDS + "/" + rfd + "/reverse", new ReceivablesCommands.Reverse(today.toString(), "Not ours"))
                .andExpect(status().isNotFound());
        command(theirs, WRITE_OFFS, writeOff(inv, "1")).andExpect(status().isNotFound());
        command(theirs, WRITE_OFFS + "/" + wo, writeOff(inv, "1")).andExpect(status().isNotFound());
        command(theirs, WRITE_OFFS + "/" + wo + "/submit", null).andExpect(status().isNotFound());
        command(theirAdmin, WRITE_OFFS + "/" + wo + "/approve", null).andExpect(status().isNotFound());
        command(theirs, WRITE_OFFS + "/" + wo + "/cancel", new ReceivablesCommands.Reason("Not ours"))
                .andExpect(status().isNotFound());
        command(
                        theirs,
                        WRITE_OFFS + "/small-balances",
                        new SettlementCommands.SmallBalances(
                                bd("10"), today.toString(), "Small balances", customer, List.of(inv)))
                .andExpect(status().isNotFound());
        // Their lists, previews and state are empty.
        for (var path : List.of(REFUNDS, WRITE_OFFS, WRITE_OFFS + "/small-balances?maxAmount=10000"))
            assertThat((List<?>)
                            json(query(theirs, path).andExpect(status().isOk())).get("items"))
                    .isEmpty();
        assertThat(settlement(theirs)).containsEntry("write_off_drafts", 0).containsEntry("refundable_advances", 0);
        assertThat(count("SELECT COUNT(*) FROM customer_refunds WHERE tenant_id=?", t))
                .isEqualTo(1);
        assertThat(str(row("SELECT status FROM customer_write_offs WHERE tenant_id=? AND id=?", t, wo), "status"))
                .isEqualTo("DRAFT");
    }

    @Test
    void theFinanceModuleGatesTheEndpointsAndTheStateKey() throws Exception {
        String inv = invoice(customer, 5);
        String wo = str(json(command(finance, WRITE_OFFS, writeOff(inv, "5")).andExpect(status().isOk())), "id");
        assertThat(json(query(finance, "/api/state"))).containsKey("receivables_settlement");
        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Core only',ARRAY[]::text[])",
                plan,
                "SETTLE_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason)
                VALUES(?,?,?,platform_business_date(),NULL,'Core only')
                """, id(), t, plan);
        for (var path : List.of(REFUNDS, WRITE_OFFS, WRITE_OFFS + "/" + wo, WRITE_OFFS + "/policy"))
            query(finance, path)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        command(finance, WRITE_OFFS + "/" + wo + "/submit", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        assertThat(json(query(finance, "/api/state").andExpect(status().isOk())))
                .doesNotContainKey("receivables_settlement");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theStateKeyListsWriteOffsAwaitingApprovalAndOldAdvances() throws Exception {
        String inv = invoice(customer, 60);
        String old = str(receive(other, today.minusDays(45), "250", List.of()), "id");
        receive(other, today.minusDays(10), "75", List.of());
        String wo = str(json(command(finance, WRITE_OFFS, writeOff(inv, "1180")).andExpect(status().isOk())), "id");
        command(finance, WRITE_OFFS + "/" + wo + "/submit", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED"));
        command(finance, WRITE_OFFS, writeOff(invoice(other, 3), "10")).andExpect(status().isOk());

        var mine = (Map<String, Object>) json(query(finance2, "/api/state")).get("receivables_settlement");
        assertThat(mine)
                .containsEntry("write_offs_awaiting_approval", 1)
                .containsEntry("write_offs_awaiting_my_approval", 1)
                .containsEntry("write_off_drafts", 1)
                .containsEntry("refundable_advances", 1)
                .containsEntry("refundable_after_days", 30);
        assertThat(dec(mine.get("write_offs_awaiting_amount"))).isEqualByComparingTo("1180");
        assertThat(dec(mine.get("refundable_amount"))).isEqualByComparingTo("250");
        assertThat((List<Map<String, Object>>) mine.get("awaiting"))
                .singleElement()
                .satisfies(r -> assertThat(r.get("id")).isEqualTo(wo))
                .satisfies(r -> assertThat(r.get("customer")).isEqualTo("Customer Co"));
        assertThat((List<Map<String, Object>>) mine.get("refundable"))
                .singleElement()
                .satisfies(r -> assertThat(r.get("id")).isEqualTo(old))
                .satisfies(r -> assertThat(r.get("days_held")).isEqualTo(45));
        // The submitter sees the count but nothing to approve; ADMIN may approve it.
        var own = (Map<String, Object>) json(query(finance, "/api/state")).get("receivables_settlement");
        assertThat(own).containsEntry("write_offs_awaiting_my_approval", 0);
        assertThat((List<?>) own.get("awaiting")).isEmpty();
        assertThat((Map<String, Object>) json(query(admin, "/api/state")).get("receivables_settlement"))
                .containsEntry("write_offs_awaiting_my_approval", 1);
        for (var role : List.of("SALES", "PLANNER", "WAREHOUSE", "VIEWER"))
            assertThat(json(query(createUser(t, role), "/api/state"))).doesNotContainKey("receivables_settlement");
        // Refunding the old advance clears it from the list.
        command(finance, REFUNDS, refund(old, "250")).andExpect(status().isOk());
        var after = (Map<String, Object>) json(query(finance2, "/api/state")).get("receivables_settlement");
        assertThat(after).containsEntry("refundable_advances", 0);
        assertThat((List<?>) after.get("refundable")).isEmpty();
    }
}
