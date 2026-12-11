package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lk.dexlanka.erp.admin.AdminCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V28 period-close checklist: every computed check in its OK, WARNING and BLOCKING states (from documents created
 * through the real commands), closing refused with the reasons while anything blocks and allowed once clear, the
 * closing record, sign-offs (who and when, idempotent) frozen once the period is closed and editable again after a
 * reopen, the administration close path gated by the same blocking checks (EP-1c), and the {@code period_close} state
 * key.
 */
class PeriodCloseChecklistTest extends PeriodCloseTestSupport {
    @Autowired
    PlatformTransactionManager transactions;

    static final List<String> ALL_CHECKS = List.of(
            "PERIOD",
            "TRIAL_BALANCE",
            "AR_RECONCILIATION",
            "AP_RECONCILIATION",
            "INVENTORY_RECONCILIATION",
            "JOURNALS_AWAITING_APPROVAL",
            "PAYMENTS_AWAITING_APPROVAL",
            "JOURNAL_DRAFTS",
            "PAYMENT_DRAFTS",
            "INVOICE_DRAFTS",
            "UNINVOICED_DELIVERIES",
            "GRNI_OPEN",
            "CUSTOMER_ADVANCES",
            "SUPPLIER_ADVANCES",
            "ACCOUNTS_TO_REVIEW");

    @Test
    void aCleanPeriodClosesOnceTheRequiredTasksAreSignedOffAndThenFreezes() throws Exception {
        posted(today, dr("BANK", "1000"), cr("OPENING_EQUITY", "1000"));
        var open = checklist(finance, today);
        assertThat(list(open, "checks")).extracting(c -> c.get("code")).containsExactlyElementsOf(ALL_CHECKS);
        assertThat(exceptions(open)).isEmpty();
        assertThat(map(open, "period")).containsEntry("status", "OPEN").containsEntry("ended", true);
        assertThat(list(open, "tasks")).hasSize(7);
        assertThat(open.get("canClose")).isEqualTo(false);
        assertThat(strings(open, "reasons")).hasSize(5).allMatch(r -> r.startsWith("Required task not signed off: "));
        close(finance, today, id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasons.length()").value(5));

        signRequired(today);
        var ready = checklist(finance, today);
        assertThat(ready.get("canClose")).isEqualTo(true);
        assertThat(map(ready, "taskSummary")).containsEntry("done", 5).containsEntry("requiredOpen", 0);

        String key = id();
        close(finance, today, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closed").value(true))
                .andExpect(jsonPath("$.warnings").value(0));
        // The existing close path ran: the period row and its audit, then the checklist's own record and audit.
        assertThat(row("SELECT closed,closed_by FROM financial_periods WHERE tenant_id=? AND end_date=?", t, today))
                .containsEntry("closed", true)
                .containsEntry("closed_by", finance.id());
        assertThat(rows(
                        "SELECT action FROM audit_events WHERE tenant_id=? AND action LIKE 'PERIOD_%' ORDER BY created_at",
                        t))
                .extracting(r -> r.get("action"))
                .contains("PERIOD_CLOSE_TASK_SIGNED_OFF", "PERIOD_CLOSED", "PERIOD_CLOSED_FROM_CHECKLIST");
        var record = row("SELECT * FROM period_closings WHERE tenant_id=? AND period_end=?", t, today);
        assertThat(record).containsEntry("closed_by", finance.id());
        assertThat(((Number) record.get("tasks_done")).intValue()).isEqualTo(5);
        assertThat(((Number) record.get("tasks_total")).intValue()).isEqualTo(7);
        assertThat(String.valueOf(record.get("checks"))).contains("AR_RECONCILIATION");
        // The two optional tasks nobody ticked are on record as not signed off.
        assertThat(count(
                        "SELECT COUNT(*) FROM period_close_signoffs WHERE tenant_id=? AND period_end=? AND NOT done",
                        t,
                        today))
                .isEqualTo(2);
        // A retry of the same command returns the stored result; nothing is closed twice.
        close(finance, today, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closed").value(true));
        assertThat(count("SELECT COUNT(*) FROM period_closings WHERE tenant_id=?", t))
                .isEqualTo(1);
        close(finance, today, id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasons[0]").value("The period is already closed"));

        var closed = checklist(finance, today);
        assertThat(map(closed, "period")).containsEntry("status", "CLOSED");
        assertThat(map(closed, "can")).containsEntry("signOff", false).containsEntry("close", false);
        assertThat(map(closed, "closing")).containsEntry("closed_by", finance.name());
        assertThat(list(closed, "tasks")).hasSize(7);
        assertThat(list(map(closed, "closing"), "checks")).hasSize(ALL_CHECKS.size());

        // Sign-offs are frozen: the command refuses and the database repeats the rule.
        String task = requiredTasks().getFirst();
        signOff(finance, today, task, false, null, id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("The period ending " + today + " is closed; its checklist can no longer change"));
        var direct = catchThrowable(() ->
                update("UPDATE period_close_signoffs SET note='changed' WHERE tenant_id=? AND task_id=?", t, task));
        assertThat(direct).hasMessageContaining("its close checklist can no longer change");
        var deleted = catchThrowable(() -> update("DELETE FROM period_close_signoffs WHERE tenant_id=?", t));
        assertThat(deleted).hasMessageContaining("never deleted");
        assertThat(catchThrowable(() -> update("UPDATE period_closings SET note='x' WHERE tenant_id=?", t)))
                .hasMessageContaining("immutable");

        // Reopening the period (existing path) makes the checklist editable again.
        command(admin, "/api/admin/periods/reopen", new AdminCommands.ReopenPeriod("Late bank charges to post"))
                .andExpect(status().isOk());
        signOff(finance, today, task, false, "Bank charges to agree", id()).andExpect(status().isOk());
        assertThat(map(checklist(finance, today), "period")).containsEntry("status", "REOPENED");
    }

    @Test
    void reconciliationBreaksAndJournalsAwaitingApprovalBlockTheCloseUntilFixed() throws Exception {
        posted(today, dr("ACCOUNTS_RECEIVABLE", "500"), cr("SALES_REVENUE", "500"));
        posted(today, dr("MAINTENANCE_EXPENSE", "300"), cr("ACCOUNTS_PAYABLE", "300"));
        posted(today, dr("RAW_INVENTORY", "200"), cr("OPENING_EQUITY", "200"));
        String submitted = draft(finance, today, dr("MAINTENANCE_EXPENSE", "75"), cr("BANK", "75"));
        command(finance, "/api/accounting/journals/" + submitted + "/submit", null)
                .andExpect(status().isOk());

        var blocked = checklist(finance, today);
        assertThat(exceptions(blocked))
                .containsExactlyInAnyOrder(
                        "AR_RECONCILIATION:BLOCKING",
                        "AP_RECONCILIATION:BLOCKING",
                        "INVENTORY_RECONCILIATION:BLOCKING",
                        "JOURNALS_AWAITING_APPROVAL:BLOCKING");
        assertThat(amount(check(blocked, "AR_RECONCILIATION"), "amount")).isEqualByComparingTo("500");
        assertThat(amount(check(blocked, "AP_RECONCILIATION"), "amount")).isEqualByComparingTo("300");
        assertThat(amount(check(blocked, "INVENTORY_RECONCILIATION"), "amount")).isEqualByComparingTo("200");
        var awaiting = check(blocked, "JOURNALS_AWAITING_APPROVAL");
        assertThat(number(awaiting, "count")).isEqualTo(1);
        assertThat(amount(awaiting, "amount")).isEqualByComparingTo("75");
        assertThat(map(awaiting, "link")).containsEntry("path", "/accounting?tab=journals&status=SUBMITTED");
        assertThat(check(blocked, "AR_RECONCILIATION").get("detail"))
                .isEqualTo(
                        "Customer balances Rs. 0.00 differ from receivables less customer advances Rs. 500.00 by Rs. 500.00");

        signRequired(today);
        long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", t);
        long signoffs = count("SELECT COUNT(*) FROM period_close_signoffs WHERE tenant_id=?", t);
        close(finance, today, id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reasons.length()").value(4))
                .andExpect(jsonPath("$.reasons[0]")
                        .value(org.hamcrest.Matchers.startsWith(
                                "Receivables reconcile to the ledger: Customer balances")))
                .andExpect(jsonPath("$.detail")
                        .value(org.hamcrest.Matchers.startsWith(
                                "The period ending " + today + " cannot be closed yet: ")));
        // Nothing of the refused command remains.
        assertThat(count("SELECT COUNT(*) FROM financial_periods WHERE tenant_id=?", t))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM period_closings WHERE tenant_id=?", t))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM period_close_signoffs WHERE tenant_id=?", t))
                .isEqualTo(signoffs);
        assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", t))
                .isEqualTo(keys);

        // Fix: reverse the direct postings to control accounts and approve the journal.
        for (var entry : rows(
                "SELECT e.id FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND l.entry_id=e.id WHERE e.tenant_id=? AND l.account IN ('ACCOUNTS_RECEIVABLE','ACCOUNTS_PAYABLE','RAW_INVENTORY')",
                t))
            command(
                            finance,
                            "/api/accounting/entries/" + entry.get("id") + "/reverse",
                            new AccountingCommands.Reverse(null, "Posted to a control account by mistake"))
                    .andExpect(status().isOk());
        command(finance2, "/api/accounting/journals/" + submitted + "/approve", null)
                .andExpect(status().isOk());
        var fixed = checklist(finance, today);
        assertThat(exceptions(fixed)).isEmpty();
        close(admin, today, id()).andExpect(status().isOk());
    }

    @Test
    void anUnbalancedLedgerBlocksTheClose() throws Exception {
        posted(today, dr("BANK", "100"), cr("OPENING_EQUITY", "100"));
        // Damaged data the database would never accept: one line without its other side.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            update("SET LOCAL session_replication_role = replica");
            String entry = id();
            update(
                    "INSERT INTO journal_entries(id,tenant_id,reference,description,actor,posting_date) VALUES(?,?,'DAMAGED','Damaged','Test',?)",
                    entry,
                    t,
                    today);
            update(
                    "INSERT INTO journal_lines(id,tenant_id,entry_id,account,debit,credit) VALUES(?,?,?,'ROUNDING',5,0)",
                    id(),
                    t,
                    entry);
        });
        var cl = checklist(finance, today);
        assertThat(exceptions(cl)).containsExactly("TRIAL_BALANCE:BLOCKING");
        assertThat(amount(check(cl, "TRIAL_BALANCE"), "amount")).isEqualByComparingTo("5");
        signRequired(today);
        close(finance, today, id())
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.reasons[0]").value(org.hamcrest.Matchers.startsWith("Trial balance balances: ")));
    }

    @Test
    void warningsAreShownAndAcceptedOnCloseWhileSubmittedPaymentsBlock() throws Exception {
        draft(finance, today, dr("MAINTENANCE_EXPENSE", "40"), cr("BANK", "40"));
        delivery("100", "25", "DN-1");
        customerAdvance(today, "1000");
        draftInvoice(today);
        purchaseReceipt("10", "12");
        supplierPayment(today, "70");
        String advance = supplierPayment(today, "250");
        payments.submit(finance, advance, id());

        var cl = checklist(finance, today);
        assertThat(exceptions(cl))
                .containsExactlyInAnyOrder(
                        "PAYMENTS_AWAITING_APPROVAL:BLOCKING",
                        "JOURNAL_DRAFTS:WARNING",
                        "PAYMENT_DRAFTS:WARNING",
                        "INVOICE_DRAFTS:WARNING",
                        "UNINVOICED_DELIVERIES:WARNING",
                        "GRNI_OPEN:WARNING",
                        "CUSTOMER_ADVANCES:WARNING");
        // The documents reconcile: dispatch, the advance, the receipt and the payment all moved their control accounts.
        assertOk(cl, "TRIAL_BALANCE", "AR_RECONCILIATION", "AP_RECONCILIATION", "INVENTORY_RECONCILIATION");
        var delivered = check(cl, "UNINVOICED_DELIVERIES");
        assertThat(number(delivered, "count")).isEqualTo(1);
        assertThat(amount(delivered, "amount")).isEqualByComparingTo("2500");
        var grni = check(cl, "GRNI_OPEN");
        assertThat(number(grni, "count")).isEqualTo(1);
        assertThat(amount(grni, "amount")).isEqualByComparingTo("120");
        assertThat(amount(check(cl, "CUSTOMER_ADVANCES"), "amount")).isEqualByComparingTo("1000");
        assertThat(amount(check(cl, "PAYMENT_DRAFTS"), "amount")).isEqualByComparingTo("70");
        assertThat(amount(check(cl, "INVOICE_DRAFTS"), "amount")).isEqualByComparingTo("590");
        assertThat(map(check(cl, "INVOICE_DRAFTS"), "link")).containsEntry("path", "/receivables?status=draft");
        assertThat(map(cl, "summary")).containsEntry("blocking", 1).containsEntry("warning", 6);

        // Approving the payment posts it as an advance: no longer blocking, now an unapplied advance.
        payments.approve(admin, advance, id());
        signRequired(today);
        var ready = checklist(finance, today);
        assertThat(exceptions(ready))
                .contains("SUPPLIER_ADVANCES:WARNING")
                .doesNotContain("PAYMENTS_AWAITING_APPROVAL:BLOCKING");
        assertOk(ready, "AP_RECONCILIATION");
        assertThat(amount(check(ready, "SUPPLIER_ADVANCES"), "amount")).isEqualByComparingTo("250");
        assertThat(ready.get("canClose")).isEqualTo(true);

        close(finance, today, id())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings").value(7));
        assertThat(((Number) row("SELECT warnings FROM period_closings WHERE tenant_id=?", t)
                                .get("warnings"))
                        .intValue())
                .isEqualTo(7);
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='PERIOD_CLOSED_FROM_CHECKLIST'",
                                t),
                        "detail"))
                .contains("7 warnings accepted (draft manual journals")
                .contains("5 of 7 tasks signed off");
    }

    @Test
    void periodOrderIsACheckAndCoveredPeriodsAreReadOnly() throws Exception {
        var future = checklist(finance, today.plusDays(10));
        assertThat(checkStatus(future, "PERIOD")).isEqualTo("BLOCKING");
        assertThat(check(future, "PERIOD").get("detail"))
                .isEqualTo("The period ends on " + today.plusDays(10) + "; it can be closed from that day");
        assertThat(map(future, "period")).containsEntry("ended", false);

        var earlier = today.minusDays(20);
        command(admin, "/api/admin/periods/close", new AdminCommands.ClosePeriod(earlier.toString()))
                .andExpect(status().isOk());
        command(admin, "/api/admin/periods/reopen", new AdminCommands.ReopenPeriod("Correction of a receipt"))
                .andExpect(status().isOk());
        var later = checklist(finance, today);
        assertThat(check(later, "PERIOD"))
                .containsEntry("status", "BLOCKING")
                .containsEntry("detail", "Close the reopened period ending " + earlier + " first");
        assertThat(map(later, "period"))
                .containsEntry("start", earlier.plusDays(1).toString());
        var reopened = checklist(finance, earlier);
        assertThat(map(reopened, "period")).containsEntry("status", "REOPENED");
        assertThat(checkStatus(reopened, "PERIOD")).isEqualTo("OK");

        // The reopened period closes again from its checklist.
        signRequired(earlier);
        close(finance, earlier, id()).andExpect(status().isOk());
        assertThat(checkStatus(checklist(finance, today), "PERIOD")).isEqualTo("OK");
        var covered = checklist(finance, earlier.minusDays(5));
        assertThat(map(covered, "period"))
                .containsEntry("status", "CLOSED")
                .containsEntry("coveredBy", earlier.toString());
        assertThat(strings(covered, "reasons"))
                .containsExactly("The period is covered by the closed period ending " + earlier);
        signOff(finance, earlier.minusDays(5), requiredTasks().getFirst(), true, null, id())
                .andExpect(status().isConflict());

        var periods = get(finance, "/api/accounting/close/periods");
        assertThat(periods.get("latestClosed")).isEqualTo(earlier.toString());
        assertThat(list(periods, "items"))
                .anySatisfy(p ->
                        assertThat(p).containsEntry("end", earlier.toString()).containsEntry("status", "CLOSED"));
        assertThat(list(periods, "items")).extracting(p -> p.get("end")).doesNotHaveDuplicates();
    }

    @Test
    void theAdministrationCloseRunsTheChecklistGateAndFreezesTheChecklistToo() throws Exception {
        String submitted = draft(finance, today, dr("MAINTENANCE_EXPENSE", "10"), cr("BANK", "10"));
        command(finance, "/api/accounting/journals/" + submitted + "/submit", null)
                .andExpect(status().isOk());
        String task = requiredTasks().getFirst();
        signOff(finance, today, task, true, "Agreed", id()).andExpect(status().isOk());
        assertThat(checkStatus(checklist(finance, today), "JOURNALS_AWAITING_APPROVAL"))
                .isEqualTo("BLOCKING");
        // EP-1c: the administration path runs the same blocking checks; it no longer closes past them.
        command(finance, "/api/admin/periods/close", new AdminCommands.ClosePeriod(today.toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.failingChecks[0].code").value("JOURNALS_AWAITING_APPROVAL"))
                .andExpect(jsonPath("$.reasons.length()").value(1))
                .andExpect(
                        jsonPath("$.detail")
                                .value(
                                        org.hamcrest.Matchers.startsWith(
                                                "The period ending " + today
                                                        + " cannot be closed while a blocking check fails: Manual journals awaiting approval")));
        assertThat(count("SELECT COUNT(*) FROM financial_periods WHERE tenant_id=?", t))
                .isZero();

        // An override with a reason, approved by a second finance user, lets it close and is named in the record.
        String override = str(
                json(command(
                                finance,
                                "/api/accounting/close/periods/" + today + "/override",
                                new PeriodCloseCommands.OverrideRequest("Approver on leave; journal checked by hand"))
                        .andExpect(status().isOk())),
                "id");
        command(finance2, "/api/admin/periods/close", new AdminCommands.ClosePeriod(today.toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("is waiting for approval")));
        command(finance, "/api/accounting/close/overrides/" + override + "/approve", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("A different finance user or administrator must approve this override"));
        command(finance2, "/api/accounting/close/overrides/" + override + "/approve", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        command(finance, "/api/admin/periods/close", new AdminCommands.ClosePeriod(today.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closed").value(true))
                .andExpect(jsonPath("$.overrideId").value(override));
        assertThat(row("SELECT status,used_by FROM period_close_overrides WHERE id=?", override))
                .containsEntry("status", "USED")
                .containsEntry("used_by", finance.id());
        assertThat(str(
                        row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='PERIOD_CLOSED'", t),
                        "detail"))
                .endsWith(" · closed with an override approved by " + finance2.name()
                        + " (Manual journals awaiting approval)");
        // The administration path keeps no checklist record of its own.
        assertThat(count("SELECT COUNT(*) FROM period_closings WHERE tenant_id=?", t))
                .isZero();
        var closed = checklist(finance, today);
        assertThat(map(closed, "period")).containsEntry("status", "CLOSED");
        assertThat(map(closed, "closing")).isNull();
        assertThat(map(closed, "override")).containsEntry("status", "USED");
        // Only what was signed is on record for a period closed without the checklist.
        assertThat(list(closed, "tasks")).extracting(x -> x.get("id")).containsExactly(task);
        signOff(finance, today, task, false, null, id()).andExpect(status().isConflict());
    }

    @Test
    void signOffsRecordWhoAndWhenAreIdempotentAndForFinanceOnly() throws Exception {
        String task = requiredTasks().getFirst();
        String key = id();
        signOff(finance, today, task, true, "Agreed to the statement", key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.done").value(true));
        var first = row("SELECT * FROM period_close_signoffs WHERE tenant_id=? AND task_id=?", t, task);
        assertThat(first)
                .containsEntry("done", true)
                .containsEntry("done_by", finance.id())
                .containsEntry("note", "Agreed to the statement");
        assertThat(first.get("done_at")).isNotNull();
        // Replay: same result, one audit event; the key with another body is refused.
        signOff(finance, today, task, true, "Agreed to the statement", key).andExpect(status().isOk());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='PERIOD_CLOSE_TASK_SIGNED_OFF'",
                        t))
                .isEqualTo(1);
        signOff(finance, today, task, false, null, key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Idempotency key was already used for a different request"));

        // Ticked again by someone else: the first tick stays, the note and last change are the new ones.
        signOff(finance2, today, task, true, "Re-checked", id()).andExpect(status().isOk());
        var again = row("SELECT * FROM period_close_signoffs WHERE tenant_id=? AND task_id=?", t, task);
        assertThat(again)
                .containsEntry("done_by", finance.id())
                .containsEntry("updated_by", finance2.id())
                .containsEntry("note", "Re-checked");
        assertThat(again.get("done_at")).isEqualTo(first.get("done_at"));
        signOff(finance2, today, task, false, null, id()).andExpect(status().isOk());
        var withdrawn = row("SELECT * FROM period_close_signoffs WHERE tenant_id=? AND task_id=?", t, task);
        assertThat(withdrawn).containsEntry("done", false);
        assertThat(withdrawn.get("done_by")).isNull();
        assertThat(rows(
                        "SELECT action,reference,detail FROM audit_events WHERE tenant_id=? AND action LIKE 'PERIOD_CLOSE_TASK_%' ORDER BY created_at",
                        t))
                .extracting(r -> r.get("action") + " " + r.get("reference") + " " + r.get("detail"))
                .containsExactly(
                        "PERIOD_CLOSE_TASK_SIGNED_OFF Period to " + today
                                + " Bank and cash reconciled to the statements · Agreed to the statement",
                        "PERIOD_CLOSE_TASK_SIGNED_OFF Period to " + today
                                + " Bank and cash reconciled to the statements · Re-checked",
                        "PERIOD_CLOSE_TASK_WITHDRAWN Period to " + today
                                + " Bank and cash reconciled to the statements");
        var item = list(checklist(finance, today), "tasks").getFirst();
        assertThat(item)
                .containsEntry("id", task)
                .containsEntry("done", false)
                .containsEntry("updatedBy", finance2.name());

        // Other roles: no checklist, no sign-off, no close.
        for (var who : List.of(planner, viewer, salesRep, warehouse)) {
            query(who, "/api/accounting/close/checklist?end=" + today).andExpect(status().isForbidden());
            query(who, "/api/accounting/close/periods").andExpect(status().isForbidden());
            query(who, "/api/accounting/close/tasks").andExpect(status().isForbidden());
            signOff(who, today, task, true, null, id()).andExpect(status().isForbidden());
            close(who, today, id()).andExpect(status().isForbidden());
        }
        query(finance, "/api/accounting/close/checklist?end=2026-02-30").andExpect(status().isBadRequest());
        signOff(finance, today, task, true, "x".repeat(401), id()).andExpect(status().isBadRequest());

        // Another tenant cannot see or sign this tenant's tasks.
        var other = createTenant("Other close");
        var otherFinance = createUser(other.id(), "FINANCE");
        signOff(otherFinance, today, task, true, null, id()).andExpect(status().isNotFound());
        var theirs = checklist(otherFinance, today);
        assertThat(list(theirs, "tasks"))
                .extracting(x -> x.get("id"))
                .doesNotContain(task)
                .hasSize(7);
        assertThat(count("SELECT COUNT(*) FROM period_close_signoffs WHERE tenant_id=?", other.id()))
                .isZero();
    }

    @Test
    void administratorsMaintainTheTaskList() throws Exception {
        var tasks = list(get(finance, "/api/accounting/close/tasks"), "items");
        assertThat(tasks).hasSize(7);
        assertThat(tasks.stream()
                        .filter(x -> Boolean.TRUE.equals(x.get("required")))
                        .count())
                .isEqualTo(5);
        var body =
                new PeriodCloseCommands.Task("Fixed asset register updated", "Additions and disposals", true, true, 45);
        command(finance, "/api/accounting/close/tasks", body).andExpect(status().isForbidden());
        String key = id();
        String created = str(
                json(command(admin, "/api/accounting/close/tasks", body, key).andExpect(status().isOk())), "id");
        command(admin, "/api/accounting/close/tasks", body, key).andExpect(status().isOk());
        command(
                        admin,
                        "/api/accounting/close/tasks",
                        new PeriodCloseCommands.Task("FIXED ASSET register updated ", null, false, true, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("A close task named \"FIXED ASSET register updated\" already exists"));
        command(admin, "/api/accounting/close/tasks", new PeriodCloseCommands.Task("No", null, true, true, 1))
                .andExpect(status().isBadRequest());
        var open = checklist(finance, today);
        assertThat(list(open, "tasks")).extracting(x -> x.get("label")).contains("Fixed asset register updated");
        assertThat(strings(open, "reasons")).contains("Required task not signed off: Fixed asset register updated");

        // Signed for this period, then retired: it stays on this period's list, but no new sign-off for others.
        signOff(finance, today, created, true, null, id()).andExpect(status().isOk());
        command(
                        admin,
                        "/api/accounting/close/tasks/" + created,
                        new PeriodCloseCommands.Task("Fixed asset register updated", "Retired", true, false, 45))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        assertThat(list(checklist(finance, today), "tasks"))
                .filteredOn(x -> created.equals(x.get("id")))
                .singleElement()
                .satisfies(x -> assertThat(x).containsEntry("retired", true).containsEntry("done", true));
        assertThat(list(checklist(finance, today.minusDays(40)), "tasks"))
                .extracting(x -> x.get("id"))
                .doesNotContain(created);
        signOff(finance, today.minusDays(40), created, true, null, id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Close task \"Fixed asset register updated\" is retired"));
        assertThat(rows(
                        "SELECT action,detail FROM audit_events WHERE tenant_id=? AND action IN ('PERIOD_CLOSE_TASK_ADDED','PERIOD_CLOSE_TASK_UPDATED') ORDER BY created_at",
                        t))
                .extracting(r -> r.get("action") + " " + r.get("detail"))
                .containsExactly(
                        "PERIOD_CLOSE_TASK_ADDED Required close task", "PERIOD_CLOSE_TASK_UPDATED Required · retired");
        assertThat(catchThrowable(
                        () -> update("DELETE FROM period_close_tasks WHERE tenant_id=? AND id=?", t, created)))
                .hasMessageContaining("cannot be deleted");

        var other = createTenant("Other tasks");
        var otherAdmin = createUser(other.id(), "ADMIN");
        command(otherAdmin, "/api/accounting/close/tasks/" + created, body).andExpect(status().isNotFound());
        assertThat(count("SELECT COUNT(*) FROM period_close_tasks WHERE tenant_id=?", other.id()))
                .isEqualTo(7);
    }

    @Test
    void theStateKeyCountsLastMonthsChecksForFinanceOnly() throws Exception {
        var lastMonth = today.withDayOfMonth(1).minusDays(1);
        var quiet = map(get(finance, "/api/state?days=14"), "period_close");
        assertThat(quiet)
                .containsEntry("period_end", lastMonth.toString())
                .containsEntry("closed", false)
                .containsEntry("entries", 0)
                .containsEntry("blocking", 0);
        posted(lastMonth, dr("BANK", "100"), cr("OPENING_EQUITY", "100"));
        String waiting = draft(finance, lastMonth, dr("MAINTENANCE_EXPENSE", "10"), cr("BANK", "10"));
        command(finance, "/api/accounting/journals/" + waiting + "/submit", null)
                .andExpect(status().isOk());
        var busy = map(get(admin, "/api/state?days=14"), "period_close");
        assertThat(busy)
                .containsEntry("entries", 1)
                .containsEntry("blocking", 1)
                .containsEntry("warnings", 0)
                .containsEntry("required_open", 5)
                .containsEntry("tasks_open", 7);
        assertThat(get(planner, "/api/state?days=14")).doesNotContainKey("period_close");
        assertThat(get(viewer, "/api/state?days=14")).doesNotContainKey("period_close");
    }
}
