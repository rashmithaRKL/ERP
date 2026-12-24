package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.backdating.BackdatingCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class BackdatingApprovalTest extends ReceivablesFixture {
    static final String SETTINGS = "/api/backdating/settings";
    static final String REQUESTS = "/api/backdating/requests";
    static final String RECEIPTS = "/api/receivables/receipts";
    static final String WRITEOFFS = "/api/receivables/write-offs";

    @Autowired
    PlatformTransactionManager transactions;

    private LocalDate old() {
        return today.minusDays(31);
    }

    private void enable() throws Exception {
        command(admin, SETTINGS, new BackdatingCommands.Settings(true, 30))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.windowStart").value(today.minusDays(30).toString()));
    }

    private BackdatingCommands.Request request(String type, String subject) {
        return new BackdatingCommands.Request(type, subject, old().toString(), "Cheque received last month");
    }

    private String ask(Actor who, String type, String subject) throws Exception {
        return str(json(command(who, REQUESTS, request(type, subject)).andExpect(status().isOk())), "id");
    }

    private void approve(String id) throws Exception {
        command(admin, REQUESTS + "/" + id + "/approve", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }

    private ReceivablesCommands.Receipt receipt(String customerId, LocalDate date) {
        return new ReceivablesCommands.Receipt(
                customerId, date.toString(), bd("100"), "CASH", "CASH", null, "", List.of());
    }

    private Map<String, Object> approval(String id) {
        return row("SELECT * FROM backdating_approvals WHERE tenant_id=? AND id=?", t, id);
    }

    @Test
    void rolesCustomerKindTenantBoundaryAndWindowStartAreChecked() throws Exception {
        query(finance, SETTINGS)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        command(finance, SETTINGS, new BackdatingCommands.Settings(true, 30)).andExpect(status().isForbidden());
        command(admin, SETTINGS, new BackdatingCommands.Settings(true, 367)).andExpect(status().isBadRequest());
        query(warehouse, SETTINGS).andExpect(status().isForbidden());
        command(finance, RECEIPTS, receipt(customer, old())).andExpect(status().isOk());
        enable();
        command(salesRep, REQUESTS, request("CUSTOMER_RECEIPT", customer)).andExpect(status().isForbidden());
        command(salesRep, REQUESTS, request("SUPPLIER_WRITE_OFF", null)).andExpect(status().isForbidden());
        command(finance, REQUESTS, request("POS_SESSION_CLOSE", null)).andExpect(status().isForbidden());
        String supplier = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Supplier','SUPPLIER')", supplier, t);
        command(finance, REQUESTS, request("CUSTOMER_RECEIPT", supplier)).andExpect(status().isNotFound());
        command(finance, REQUESTS, request("CUSTOMER_RECEIPT", id())).andExpect(status().isNotFound());
        var firstOpen = today.minusDays(30);
        command(finance, RECEIPTS, receipt(customer, firstOpen)).andExpect(status().isOk());
        command(
                        finance,
                        REQUESTS,
                        new BackdatingCommands.Request(
                                "CUSTOMER_RECEIPT", customer, firstOpen.toString(), "Not needed"))
                .andExpect(status().isConflict());
        command(
                        finance,
                        REQUESTS,
                        new BackdatingCommands.Request("CUSTOMER_RECEIPT", customer, old().toString(), "   no  "))
                .andExpect(status().isBadRequest());
        var someone = createUser(createTenant().id(), "ADMIN");
        command(someone, SETTINGS, new BackdatingCommands.Settings(true, 30)).andExpect(status().isOk());
        command(someone, REQUESTS, request("CUSTOMER_RECEIPT", customer)).andExpect(status().isNotFound());
        String id = ask(admin, "CUSTOMER_RECEIPT", customer);
        command(someone, REQUESTS + "/" + id + "/approve", null).andExpect(status().isNotFound());
        command(admin, REQUESTS + "/" + id + "/approve", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BACKDATING_SELF_APPROVAL"));
    }

    @Test
    void refusalRollbackPendingApprovalAndReplayStayWithTheRequester() throws Exception {
        enable();
        String postKey = id(), askKey = id(), approveKey = id();
        var body = receipt(customer, old());
        command(finance, RECEIPTS, body, postKey)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BACKDATING_APPROVAL_REQUIRED"))
                .andExpect(jsonPath("$.postingDate").value(old().toString()))
                .andExpect(jsonPath("$.subjectId").value(customer))
                .andExpect(jsonPath("$.subjectLabel").value("Customer Co"));
        assertThat(count("SELECT count(*) FROM customer_receipts WHERE tenant_id=?", t))
                .isZero();
        var request = request("CUSTOMER_RECEIPT", customer);
        var result = json(command(finance, REQUESTS, request, askKey).andExpect(status().isOk()));
        String id = str(result, "id");
        assertThat(json(command(finance, REQUESTS, request, askKey).andExpect(status().isOk())))
                .isEqualTo(result);
        command(finance2, REQUESTS, request, askKey).andExpect(status().isConflict());
        command(finance, REQUESTS, request).andExpect(status().isConflict());
        command(finance, RECEIPTS, body, postKey)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.pendingRequestId").value(id));
        query(finance2, "/api/state?days=14")
                .andExpect(jsonPath("$.backdating.awaiting[0].id").value(id));
        query(salesRep, REQUESTS).andExpect(jsonPath("$.items").isEmpty());
        String path = REQUESTS + "/" + id + "/approve";
        command(finance, path, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BACKDATING_SELF_APPROVAL"));
        command(finance2, path, null, approveKey).andExpect(status().isOk());
        command(finance, path, null, approveKey).andExpect(status().isConflict());
        command(finance2, RECEIPTS, body).andExpect(status().isConflict());
        command(finance, RECEIPTS, receipt(other, old())).andExpect(status().isConflict());
        command(finance, RECEIPTS, receipt(customer, old().minusDays(1))).andExpect(status().isConflict());
        String wildcard = ask(finance, "CUSTOMER_RECEIPT", null);
        approve(wildcard);
        var posted = json(command(finance, RECEIPTS, body, postKey).andExpect(status().isOk()));
        assertThat(json(command(finance, RECEIPTS, body, postKey).andExpect(status().isOk())))
                .isEqualTo(posted);
        assertThat(approval(id))
                .containsEntry("status", "USED")
                .containsEntry("used_by", finance.id())
                .containsEntry("used_reference", posted.get("number"));
        assertThat(approval(wildcard)).containsEntry("status", "APPROVED");
        command(finance, RECEIPTS, receipt(other, old())).andExpect(status().isOk());
        command(finance, RECEIPTS, body).andExpect(status().isConflict());
        assertThat(count("SELECT count(*) FROM journal_entries WHERE tenant_id=?", t))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='BACKDATING_APPROVAL_USED'", t))
                .isEqualTo(2);
        assertThatThrownBy(() -> update("DELETE FROM backdating_approvals WHERE id=?", id))
                .hasMessageContaining("permanent");
        assertThatThrownBy(() -> update("UPDATE backdating_approvals SET reason='Edited' WHERE id=?", id))
                .hasMessageContaining("immutable");
    }

    @Test
    void cancellationRejectionAndClosingAfterRequestDoNotAllowThePosting() throws Exception {
        enable();
        String id = ask(finance, "CUSTOMER_RECEIPT", customer);
        command(finance, REQUESTS + "/" + id + "/reject", new BackdatingCommands.Reject("Incorrect date"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BACKDATING_SELF_APPROVAL"));
        command(admin, REQUESTS + "/" + id + "/reject", new BackdatingCommands.Reject("Incorrect date"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        String cancelled = ask(finance, "CUSTOMER_RECEIPT", customer);
        approve(cancelled);
        command(finance, REQUESTS + "/" + cancelled + "/cancel", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        command(finance, RECEIPTS, receipt(customer, old())).andExpect(status().isConflict());
        String waiting = ask(finance, "CUSTOMER_RECEIPT", customer);
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t, old());
        command(admin, REQUESTS + "/" + waiting + "/approve", null).andExpect(status().isConflict());
        command(finance, REQUESTS, request("CUSTOMER_RECEIPT", other)).andExpect(status().isConflict());
        assertThat(approval(waiting)).containsEntry("status", "REQUESTED");
        var page = json(query(admin, REQUESTS + "?limit=1").andExpect(status().isOk()));
        query(admin, REQUESTS + "?limit=1&before=" + page.get("next"))
                .andExpect(jsonPath("$.items[0].id").value(cancelled));
    }

    @Test
    void oneGrantCannotPostTwiceInTheSameTransactionAndRollsBackWithTheEntry() throws Exception {
        enable();
        String id = ask(finance, "CUSTOMER_RECEIPT", null);
        approve(id);
        var tx = new TransactionTemplate(transactions);
        assertThatThrownBy(() -> TenantContext.run(
                        t,
                        () -> tx.executeWithoutResult(status -> {
                            var receipt = receipts.record(finance, receipt(customer, old()), id());
                            update(
                                    "INSERT INTO journal_entries(id,tenant_id,reference,description,actor,posting_date) VALUES(?,?,?,'Unapproved',?,?)",
                                    id(),
                                    t,
                                    receipt.get("number"),
                                    finance.name(),
                                    old());
                        })))
                .hasMessageContaining("needs an approved backdating request");
        assertThat(approval(id)).containsEntry("status", "APPROVED");
        assertThat(count("SELECT count(*) FROM journal_entries WHERE tenant_id=?", t))
                .isZero();
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    receipts.record(finance, receipt(customer, old()), id());
                    receipts.record(finance, receipt(other, old()), id());
                }))
                .hasMessageContaining("BACKDATING_APPROVAL_REQUIRED");
        assertThat(approval(id)).containsEntry("status", "APPROVED");
    }

    @Test
    void concurrentPostingsCannotShareOneApproval() throws Exception {
        enable();
        approve(ask(finance, "CUSTOMER_RECEIPT", customer));
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Integer> attempt = () -> command(finance, RECEIPTS, receipt(customer, old()))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            var results = executor.invokeAll(List.of(attempt, attempt), 20, TimeUnit.SECONDS);
            assertThat(List.of(results.getFirst().get(), results.getLast().get()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(count("SELECT count(*) FROM customer_receipts WHERE tenant_id=?", t))
                .isEqualTo(1);
    }

    @Test
    void writeOffSubjectsAreDraftsAndTheBatchConsumesOnlyItsOwnGrant() throws Exception {
        String first = posted(customer, old(), charge("First", "1", "10", null));
        String second = posted(customer, old(), charge("Second", "1", "10", null));
        enable();
        String id = str(
                json(command(
                                finance,
                                WRITEOFFS,
                                new SettlementCommands.WriteOff(first, old().toString(), bd("1"), "Uncollectable"))
                        .andExpect(status().isOk())),
                "id");
        command(finance, WRITEOFFS + "/" + id + "/submit", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subjectId").value(id));
        command(finance, REQUESTS, request("CUSTOMER_WRITE_OFF", first)).andExpect(status().isNotFound());
        approve(ask(finance, "CUSTOMER_WRITE_OFF", id));
        var batch = new SettlementCommands.SmallBalances(
                bd("50"), old().toString(), "Old small balances", customer, List.of(first, second));
        command(finance, WRITEOFFS + "/small-balances", batch)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subjectId").isEmpty());
        command(finance, WRITEOFFS + "/" + id + "/submit", null).andExpect(status().isOk());
        String single = ask(finance, "CUSTOMER_WRITE_OFF", null);
        approve(single);
        command(finance, WRITEOFFS + "/small-balances", batch)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.documentType").value("CUSTOMER_WRITE_OFF_BATCH"));
        command(finance, REQUESTS, request("CUSTOMER_WRITE_OFF_BATCH", id)).andExpect(status().isBadRequest());
        String grant = ask(finance, "CUSTOMER_WRITE_OFF_BATCH", null);
        approve(grant);
        var result = json(command(finance, WRITEOFFS + "/small-balances", batch)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.posted").value(2)));
        assertThat(approval(grant)).containsEntry("used_reference", result.get("batch"));
        assertThat(approval(single)).containsEntry("status", "APPROVED");
        assertThat(journalImbalance()).isZero();
    }
}
