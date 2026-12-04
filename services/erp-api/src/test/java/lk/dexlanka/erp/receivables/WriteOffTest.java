package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.admin.AdminCommands;
import lk.dexlanka.erp.platform.Actor;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V46 invoice write-offs: posting below the CUSTOMER_WRITE_OFF threshold on submit (Dr BAD_DEBT_EXPENSE / Cr
 * ACCOUNTS_RECEIVABLE, tax untouched), independent approval above it (never the creator, editor or submitter, ADMIN
 * included), return, edit, cancel, the invoice settled like an allocation and reopened by a reversal, the date and
 * open-amount rules, closed periods, and the bulk small-balance write-off.
 */
class WriteOffTest extends ReceivablesFixture {
    static final String WRITE_OFFS = "/api/receivables/write-offs";

    @Autowired
    WriteOffService writeOffs;

    SettlementCommands.WriteOff body(String invoiceId, LocalDate date, String amount) {
        return new SettlementCommands.WriteOff(invoiceId, date.toString(), bd(amount), "Uncollectable balance");
    }

    /** A draft write-off by {@code who}; returns its id. */
    String draftWriteOff(Actor who, String invoiceId, LocalDate date, String amount) throws Exception {
        return str(json(command(who, WRITE_OFFS, body(invoiceId, date, amount)).andExpect(status().isOk())), "id");
    }

    Map<String, Object> submit(Actor who, String id) throws Exception {
        return json(command(who, WRITE_OFFS + "/" + id + "/submit", null).andExpect(status().isOk()));
    }

    Map<String, Object> writeOffRow(String id) {
        return row("SELECT * FROM customer_write_offs WHERE tenant_id=? AND id=?", t, id);
    }

    void policy(String threshold) throws Exception {
        command(
                        admin,
                        "/api/admin/approval-policies/CUSTOMER_WRITE_OFF",
                        new AdminCommands.Policy(true, threshold == null ? null : bd(threshold), List.of("FINANCE")))
                .andExpect(status().isOk());
    }

    /** A posted 1,180.00 invoice (1,000.00 + 18 % VAT) dated {@code days} back. */
    String invoice(String customerId, int days) {
        return posted(customerId, today.minusDays(days), charge("Mould trial " + id(), "1", "1000", null));
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> settlement(lk.dexlanka.erp.platform.Actor who) throws Exception {
        return (Map<String, Object>) json(query(who, "/api/state")).get("receivables_settlement");
    }

    @Test
    void aSmallWriteOffPostsOnSubmitSettlesTheInvoiceAndLeavesTaxAlone() throws Exception {
        String inv = invoice(customer, 10);
        receive(customer, today.minusDays(5), "1179.50", List.of(alloc(inv, "1179.50")));
        assertThat(statusOf(inv)).isEqualTo("PARTLY_PAID");
        long taxLines = count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t);
        var outputTax = balance("OUTPUT_TAX");
        var taxRegister =
                decimal("SELECT COALESCE(SUM(tax),0) FROM tax_lines WHERE tenant_id=? AND source_id=?", t, inv);

        var draft = json(command(
                        finance,
                        WRITE_OFFS,
                        new SettlementCommands.WriteOff(
                                inv, today.toString(), bd("0.50"), "Rounding remainder of the transfer"))
                .andExpect(status().isOk()));
        String id = str(draft, "id");
        String number = str(draft, "number");
        assertThat(number).startsWith("WO-");
        assertThat(draft.get("status")).isEqualTo("DRAFT");
        assertThat(open(inv)).isEqualByComparingTo("0.50");

        // Within the default Rs. 1,000 threshold: posted on submit, audited as auto-approved by policy.
        assertThat(submit(finance, id)).containsEntry("status", "POSTED");
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='CUSTOMER_WRITE_OFF_AUTO_APPROVED' AND reference=?",
                                t,
                                number),
                        "detail"))
                .contains("within the Rs. 1000.00 approval threshold");
        assertThat(movement("BAD_DEBT_EXPENSE", number)).isEqualByComparingTo("0.50");
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isEqualByComparingTo("-0.50");
        // The invoice is settled like an allocation: PAID, nothing open, paid stays the cash received.
        var settled = invoice(inv);
        assertThat(settled.get("status")).isEqualTo("PAID");
        assertThat(dec(settled.get("written_off_amount"))).isEqualByComparingTo("0.50");
        assertThat(dec(settled.get("paid_amount"))).isEqualByComparingTo("1179.50");
        assertThat(open(inv)).isZero();
        // Tax is untouched: no tax line, no output-tax movement, the register of the invoice unchanged.
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t)).isEqualTo(taxLines);
        assertThat(balance("OUTPUT_TAX")).isEqualByComparingTo(outputTax);
        assertThat(movement("OUTPUT_TAX", number)).isZero();
        assertThat(decimal("SELECT COALESCE(SUM(tax),0) FROM tax_lines WHERE tenant_id=? AND source_id=?", t, inv))
                .isEqualByComparingTo(taxRegister);
        assertThat(balance("ACCOUNTS_RECEIVABLE").add(balance("CUSTOMER_ADVANCES")))
                .isEqualByComparingTo(openBalance(customer));
        // Nothing more to write off on a paid invoice.
        command(finance, WRITE_OFFS, body(inv, today, "0.01"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(Matchers.containsString("only posted invoices with an open amount")));

        // Reversal (the debt was recovered): not before the write-off, reopens the invoice with the opposite entry.
        String reverse = WRITE_OFFS + "/" + id + "/reverse";
        command(
                        finance,
                        reverse,
                        new ReceivablesCommands.Reverse(today.minusDays(1).toString(), "Customer paid it"))
                .andExpect(status().isConflict());
        var reversed = json(command(
                        finance,
                        reverse,
                        new ReceivablesCommands.Reverse(today.toString(), "Customer paid the remainder"))
                .andExpect(status().isOk()));
        assertThat(reversed).containsEntry("status", "REVERSED").containsEntry("invoiceStatus", "PARTLY_PAID");
        assertThat(open(inv)).isEqualByComparingTo("0.50");
        assertThat(movement("BAD_DEBT_EXPENSE", number)).isZero();
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isZero();
        command(finance, reverse, new ReceivablesCommands.Reverse(today.toString(), "Again, by mistake"))
                .andExpect(status().isConflict());
        // The recovered amount can be received again.
        receive(customer, today, "0.50", List.of(alloc(inv, "0.50")));
        assertThat(statusOf(inv)).isEqualTo("PAID");
        // History is protected.
        assertThatThrownBy(() -> update(
                        "UPDATE customer_write_offs SET reason='changed later' WHERE tenant_id=? AND id=?", t, id))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM customer_write_offs WHERE tenant_id=? AND id=?", t, id))
                .hasMessageContaining("cannot be deleted");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void aboveTheThresholdAnIndependentApproverPostsIt() throws Exception {
        policy("100");
        String inv = invoice(customer, 10);
        String id = draftWriteOff(finance, inv, today, "1180");
        // A draft can be edited, a submitted write-off not.
        command(finance, WRITE_OFFS + "/" + id, body(inv, today, "1000")).andExpect(status().isOk());
        assertThat(submit(finance, id)).containsEntry("status", "SUBMITTED");
        var w = writeOffRow(id);
        assertThat(w.get("approval_required")).isEqualTo(true);
        assertThat(dec(w.get("approval_threshold"))).isEqualByComparingTo("100");
        command(finance, WRITE_OFFS + "/" + id, body(inv, today, "900")).andExpect(status().isConflict());
        assertThat(open(inv)).isEqualByComparingTo("1180");

        // Who may approve: the state key and the tabs agree with the commands.
        assertThat(settlement(finance2))
                .containsEntry("write_offs_awaiting_approval", 1)
                .containsEntry("write_offs_awaiting_my_approval", 1);
        assertThat(settlement(finance)).containsEntry("write_offs_awaiting_my_approval", 0);
        assertThat((List<?>) json(query(finance2, WRITE_OFFS + "?status=mine")).get("items"))
                .hasSize(1);
        assertThat((List<?>) json(query(finance, WRITE_OFFS + "?status=mine")).get("items"))
                .isEmpty();
        assertThat(json(query(finance2, WRITE_OFFS + "/" + id)).get("mayApprove"))
                .isEqualTo(true);
        assertThat(json(query(finance, WRITE_OFFS + "/" + id)).get("mayApprove"))
                .isEqualTo(false);

        // Never the creator/submitter; never a role outside the policy.
        command(finance, WRITE_OFFS + "/" + id + "/approve", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("different authorized person")));
        for (var who : List.of(salesRep, planner, viewer))
            command(who, WRITE_OFFS + "/" + id + "/approve", null).andExpect(status().isForbidden());
        String approveKey = id();
        var approved = json(command(finance2, WRITE_OFFS + "/" + id + "/approve", null, approveKey)
                .andExpect(status().isOk()));
        assertThat(approved).containsEntry("status", "POSTED");
        // Idempotent retry of the approval.
        command(finance2, WRITE_OFFS + "/" + id + "/approve", null, approveKey).andExpect(status().isOk());
        assertThat(writeOffRow(id).get("approved_by")).isEqualTo(finance2.id());
        assertThat(movement("BAD_DEBT_EXPENSE", str(approved, "number"))).isEqualByComparingTo("1000");
        assertThat(statusOf(inv)).isEqualTo("PARTLY_PAID");
        assertThat(open(inv)).isEqualByComparingTo("180");

        // ADMIN cannot approve its own write-off either; the database repeats the rule.
        String own = draftWriteOff(admin, inv, today, "180");
        assertThat(submit(admin, own)).containsEntry("status", "SUBMITTED");
        command(admin, WRITE_OFFS + "/" + own + "/approve", null).andExpect(status().isConflict());
        assertThatThrownBy(() -> update(
                        "UPDATE customer_write_offs SET approved_by=created_by WHERE tenant_id=? AND id=?", t, own))
                .hasMessageContaining("check");
        // Returned to draft with a reason, edited, resubmitted, then cancelled.
        command(
                        finance,
                        WRITE_OFFS + "/" + own + "/return",
                        new ReceivablesCommands.Reason("Attach the liquidator's letter"))
                .andExpect(status().isOk());
        assertThat(writeOffRow(own)).containsEntry("status", "DRAFT").containsEntry("submitted_by", null);
        command(admin, WRITE_OFFS + "/" + own, body(inv, today, "100")).andExpect(status().isOk());
        command(finance, WRITE_OFFS + "/" + own + "/return", new ReceivablesCommands.Reason("Nothing to return"))
                .andExpect(status().isConflict());
        command(
                        finance,
                        WRITE_OFFS + "/" + own + "/cancel",
                        new ReceivablesCommands.Reason("Customer will pay after all"))
                .andExpect(status().isOk());
        assertThat(writeOffRow(own)).containsEntry("status", "CANCELLED");
        command(finance, WRITE_OFFS + "/" + own + "/submit", null).andExpect(status().isConflict());
        command(finance, WRITE_OFFS + "/" + own + "/cancel", new ReceivablesCommands.Reason("Cancel it twice"))
                .andExpect(status().isConflict());
        // A posted write-off is reversed, not cancelled.
        command(finance, WRITE_OFFS + "/" + id + "/cancel", new ReceivablesCommands.Reason("Too late to cancel"))
                .andExpect(status().isConflict());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('CUSTOMER_WRITE_OFF_CREATED','CUSTOMER_WRITE_OFF_UPDATED','CUSTOMER_WRITE_OFF_SUBMITTED','CUSTOMER_WRITE_OFF_APPROVED','CUSTOMER_WRITE_OFF_RETURNED','CUSTOMER_WRITE_OFF_CANCELLED')",
                        t))
                .isEqualTo(9);
    }

    @Test
    void openAmountDateAndPeriodRules() throws Exception {
        String inv = invoice(customer, 10);
        receive(customer, today.minusDays(4), "180", List.of(alloc(inv, "180")));
        // Not more than is open, less what other write-offs are waiting for.
        command(finance, WRITE_OFFS, body(inv, today, "1000.01")).andExpect(status().isConflict());
        String waiting = draftWriteOff(finance, inv, today, "600");
        command(finance, WRITE_OFFS, body(inv, today, "400.01"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("other write-offs waiting")));
        // Dates: not before the invoice or its latest settlement, not in the future.
        command(finance, WRITE_OFFS, body(inv, today.minusDays(11), "1")).andExpect(status().isConflict());
        command(finance, WRITE_OFFS, body(inv, today.minusDays(5), "1"))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value(Matchers.containsString("last settled on " + today.minusDays(4))));
        command(finance, WRITE_OFFS, body(inv, today.plusDays(1), "1")).andExpect(status().isConflict());
        command(finance, WRITE_OFFS, body(inv, today, "0")).andExpect(status().isBadRequest());
        command(finance, WRITE_OFFS, new SettlementCommands.WriteOff(inv, today.toString(), bd("1"), "Bad"))
                .andExpect(status().isBadRequest());
        // A draft invoice cannot be written off.
        String draftInvoice = draft(finance, customer, today, charge("Draft service", "1", "10", null));
        command(finance, WRITE_OFFS, body(draftInvoice, today, "1")).andExpect(status().isConflict());

        // The invoice is paid after the write-off was submitted: its approval is refused.
        policy("100");
        assertThat(submit(finance, waiting)).containsEntry("status", "SUBMITTED");
        receive(customer, today, "500", List.of(alloc(inv, "500")));
        command(finance2, WRITE_OFFS + "/" + waiting + "/approve", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("now more than the open amount")));
        assertThat(writeOffRow(waiting)).containsEntry("status", "SUBMITTED");

        // Closed periods: a draft dated in one cannot be submitted; a reversal cannot be dated in one.
        String early = draftWriteOff(finance, invoice(other, 10), today.minusDays(2), "100");
        String small = draftWriteOff(finance, invoice(other, 10), today.minusDays(2), "50");
        assertThat(submit(finance, small)).containsEntry("status", "POSTED");
        closePeriodThrough(today.minusDays(1));
        command(finance, WRITE_OFFS + "/" + early + "/submit", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("is closed")));
        assertThat(writeOffRow(early)).containsEntry("status", "DRAFT");
        command(
                        finance,
                        WRITE_OFFS + "/" + small + "/reverse",
                        new ReceivablesCommands.Reverse(today.minusDays(1).toString(), "Recovered after all"))
                .andExpect(status().isConflict());
        command(
                        finance,
                        WRITE_OFFS + "/" + small + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Recovered after all"))
                .andExpect(status().isOk());
        // The edited draft moves to an open date; at the threshold it is still within it and posts.
        command(finance, WRITE_OFFS + "/" + early, body(str(writeOffRow(early), "invoice_id"), today, "100"))
                .andExpect(status().isOk());
        assertThat(submit(finance, early)).containsEntry("status", "POSTED");
    }

    @Test
    void writeOffsAppearInTheStatementAndAgeingWhichReconcileWithTheLedger() throws Exception {
        String inv = invoice(customer, 40);
        String recovered = invoice(customer, 40);
        String a = draftWriteOff(finance, inv, today.minusDays(3), "500");
        assertThat(submit(finance, a)).containsEntry("status", "POSTED");
        String b = draftWriteOff(finance, recovered, today.minusDays(2), "100");
        submit(finance, b);
        command(
                        finance,
                        WRITE_OFFS + "/" + b + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Debt recovered"))
                .andExpect(status().isOk());

        var st = json(query(
                        salesRep,
                        "/api/receivables/customers/" + customer + "/statement?from=" + today.minusDays(5) + "&to="
                                + today)
                .andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) st.get("lines");
        assertThat(lines)
                .extracting(l -> l.get("type"))
                .containsExactly("WRITE_OFF", "WRITE_OFF", "WRITE_OFF_REVERSAL");
        assertThat(dec(st.get("opening"))).isEqualByComparingTo("2360");
        assertThat(dec(st.get("closing"))).isEqualByComparingTo("1860");
        @SuppressWarnings("unchecked")
        var rec = (Map<String, Object>) st.get("reconciliation");
        assertThat(balance("ACCOUNTS_RECEIVABLE", today).add(balance("CUSTOMER_ADVANCES", today)))
                .isEqualByComparingTo(dec(rec.get("ledger_balance")));
        assertThat(openBalance(customer)).isEqualByComparingTo("1860");
        // As of yesterday both write-offs stood.
        var yesterday = json(query(
                finance,
                "/api/receivables/customers/" + customer + "/statement?from=" + today.minusDays(5) + "&to="
                        + today.minusDays(1)));
        assertThat(dec(yesterday.get("closing"))).isEqualByComparingTo("1760");
        assertThat(balance("ACCOUNTS_RECEIVABLE", today.minusDays(1))
                        .add(balance("CUSTOMER_ADVANCES", today.minusDays(1))))
                .isEqualByComparingTo("1760");
        @SuppressWarnings("unchecked")
        var ageing = (Map<String, Object>) yesterday.get("ageing");
        assertThat(dec(ageing.get("days_1_30"))).isEqualByComparingTo("1760");
        // The ageing before the write-offs had the full amounts.
        @SuppressWarnings("unchecked")
        var earlier = (Map<String, Object>)
                json(query(finance, "/api/receivables/customers/" + customer + "/statement?to=" + today.minusDays(4)))
                        .get("ageing");
        assertThat(dec(earlier.get("balance"))).isEqualByComparingTo("2360");

        // The read model: tabs, filters, CSV, the policy.
        var page = json(query(finance, WRITE_OFFS + "?status=posted&customerId=" + customer));
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) page.get("items");
        assertThat(items).extracting(r -> r.get("id")).containsExactly(a);
        assertThat((List<?>) json(query(finance, WRITE_OFFS + "?invoiceId=" + recovered))
                        .get("items"))
                .hasSize(1);
        assertThat((List<?>) json(query(finance, WRITE_OFFS + "?limit=1")).get("items"))
                .hasSize(1);
        query(finance, WRITE_OFFS + "/export?status=reversed")
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(Matchers.containsString("Debt recovered")));
        var policy = json(query(finance, WRITE_OFFS + "/policy").andExpect(status().isOk()));
        assertThat(dec(policy.get("amountThreshold"))).isEqualByComparingTo("1000");
        assertThat(policy.get("approverRoles")).isEqualTo(List.of("FINANCE"));
    }

    @Test
    void smallBalancesAreWrittenOffInBulkUnderThePolicy() throws Exception {
        policy("10");
        String tiny = invoice(customer, 20);
        String small = invoice(customer, 15);
        String large = invoice(customer, 10);
        String foreign = invoice(other, 20);
        receive(customer, today.minusDays(3), "1179.60", List.of(alloc(tiny, "1179.60")));
        receive(customer, today.minusDays(3), "1155", List.of(alloc(small, "1155")));
        receive(other, today.minusDays(3), "1179.25", List.of(alloc(foreign, "1179.25")));

        var preview =
                json(query(finance, WRITE_OFFS + "/small-balances?maxAmount=50").andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) preview.get("items");
        assertThat(items).extracting(r -> r.get("id")).containsExactlyInAnyOrder(tiny, small, foreign);
        assertThat(items)
                .filteredOn(r -> small.equals(r.get("id")))
                .singleElement()
                .satisfies(r -> assertThat(r.get("approval_required")).isEqualTo(true));
        assertThat(dec(preview.get("total"))).isEqualByComparingTo("26.15");
        assertThat(preview.get("approvalRequired")).isEqualTo(1);
        assertThat((List<?>) json(query(finance, WRITE_OFFS + "/small-balances?maxAmount=50&customerId=" + customer))
                        .get("items"))
                .hasSize(2);
        query(finance, WRITE_OFFS + "/small-balances?maxAmount=abc").andExpect(status().isBadRequest());
        query(finance, WRITE_OFFS + "/small-balances?maxAmount=0").andExpect(status().isConflict());
        query(finance, WRITE_OFFS + "/small-balances?maxAmount=10000.01").andExpect(status().isConflict());

        // An invoice above the limit cannot be picked; the limit has a ceiling.
        command(
                        finance,
                        WRITE_OFFS + "/small-balances",
                        new SettlementCommands.SmallBalances(
                                bd("50"), today.toString(), "Small balances", null, List.of(large)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("no longer has a small open balance")));
        command(
                        finance,
                        WRITE_OFFS + "/small-balances",
                        new SettlementCommands.SmallBalances(
                                bd("10000.01"), today.toString(), "Small balances", null, null))
                .andExpect(status().isBadRequest());

        String key = id();
        var bulk = new SettlementCommands.SmallBalances(
                bd("50"), today.toString(), "Small balances after the November statements", customer, null);
        var done =
                json(command(finance, WRITE_OFFS + "/small-balances", bulk, key).andExpect(status().isOk()));
        assertThat(done.get("count")).isEqualTo(2);
        assertThat(done.get("posted")).isEqualTo(1);
        assertThat(done.get("awaitingApproval")).isEqualTo(1);
        assertThat(str(done, "batch")).startsWith("WOB-");
        assertThat(statusOf(tiny)).isEqualTo("PAID");
        assertThat(open(tiny)).isZero();
        assertThat(statusOf(small)).isEqualTo("PARTLY_PAID");
        assertThat(rows("SELECT kind,batch_id,status FROM customer_write_offs WHERE tenant_id=? ORDER BY amount", t))
                .extracting(r -> r.get("kind") + ":" + r.get("batch_id") + ":" + r.get("status"))
                .containsExactly(
                        "SMALL_BALANCE:" + done.get("batch") + ":POSTED",
                        "SMALL_BALANCE:" + done.get("batch") + ":SUBMITTED");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='CUSTOMER_WRITE_OFF_BATCH' AND reference=?",
                        t,
                        done.get("batch")))
                .isEqualTo(1);
        // Idempotent replay; nothing left to write off for this customer (the waiting one counts as pending).
        var replay =
                json(command(finance, WRITE_OFFS + "/small-balances", bulk, key).andExpect(status().isOk()));
        assertThat(replay.get("batch")).isEqualTo(done.get("batch"));
        assertThat(count("SELECT COUNT(*) FROM customer_write_offs WHERE tenant_id=?", t))
                .isEqualTo(2);
        command(
                        finance,
                        WRITE_OFFS + "/small-balances",
                        new SettlementCommands.SmallBalances(
                                bd("50"), today.toString(), "Small balances", customer, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("No open invoice")));
        // The other customer's invoice is still open; the ledger and the subledger agree.
        assertThat(open(foreign)).isEqualByComparingTo("0.75");
        assertThat(balance("ACCOUNTS_RECEIVABLE").add(balance("CUSTOMER_ADVANCES")))
                .isEqualByComparingTo(openBalance(customer).add(openBalance(other)));
    }
}
