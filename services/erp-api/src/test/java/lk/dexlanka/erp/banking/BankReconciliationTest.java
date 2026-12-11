package lk.dexlanka.erp.banking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.accounting.AccountingCommands;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * V80 reconciliation: the figures (book, statement, outstanding deposits, unpresented payments, unrecorded items,
 * difference), finalise rules (zero difference; a second person when the finaliser made adjustments), locks on matched
 * lines (no unmatch, no reversal, no re-import), ADMIN reopen with a reason, and the CSV report.
 */
class BankReconciliationTest extends BankingTestSupport {
    String account;
    String rct;
    String pay;
    String unpresented;

    /**
     * Book: opening 1,000 on the opening date, receipt +5,000 (day −20), payment −1,200 (day −15), payment −800 (day −5,
     * not presented). Statement: the receipt (day −19), the payment (day −14) and a −50 service charge (day −10).
     */
    void scenario() throws Exception {
        bankLine(opening, "1000.00", "OPEN-1");
        account = register("1000.00");
        rct = bankLine(today.minusDays(20), "5000.00", "RCT-0001");
        pay = bankLine(today.minusDays(15), "-1200.00", "PAY-0001");
        unpresented = bankLine(today.minusDays(5), "-800.00", "PAY-0002");
        importRows(
                account,
                today.minusDays(19) + ";DEPOSIT RCT-0001;RCT-0001;5000.00",
                today.minusDays(14) + ";CHEQUE PAY-0001;PAY-0001;-1200.00",
                today.minusDays(10) + ";SERVICE CHARGE;SC;-50.00");
        command(
                        finance,
                        BANKING + "/accounts/" + account + "/matches",
                        new BankingCommands.Match(List.of(
                                new BankingCommands.Group(
                                        List.of(statementLine(account, "DEPOSIT RCT-0001")),
                                        List.of(rct),
                                        null,
                                        null,
                                        null),
                                new BankingCommands.Group(
                                        List.of(statementLine(account, "CHEQUE PAY-0001")),
                                        List.of(pay),
                                        null,
                                        null,
                                        null))))
                .andExpect(status().isOk());
    }

    String create(String endDate, String declared) throws Exception {
        return str(
                json(command(
                                finance,
                                BANKING + "/accounts/" + account + "/reconciliations",
                                new BankingCommands.Reconciliation(
                                        endDate, declared == null ? null : new BigDecimal(declared)))
                        .andExpect(status().isOk())),
                "id");
    }

    @Test
    void computesTheFiguresAndFinalisesOnlyAtZeroDifference() throws Exception {
        scenario();
        String end = today.minusDays(2).toString();
        String rec = create(end, "4700.00");
        var detail = get(finance, BANKING + "/reconciliations/" + rec);
        @SuppressWarnings("unchecked")
        var f = (Map<String, Object>) detail.get("figures");
        assertThat(num(f.get("bookBalance"))).isEqualByComparingTo("4000");
        assertThat(num(f.get("statementBalance"))).isEqualByComparingTo("4700");
        assertThat(f.get("statementBalanceSource")).isEqualTo("DECLARED");
        assertThat(num(f.get("statementLinesBalance"))).isEqualByComparingTo("4750");
        assertThat(num(f.get("outstandingDeposits"))).isEqualByComparingTo("0");
        assertThat(num(f.get("unpresentedPayments"))).isEqualByComparingTo("800");
        assertThat(num(f.get("unrecordedItems"))).isEqualByComparingTo("-50");
        assertThat(num(f.get("difference"))).isEqualByComparingTo("-50");
        assertThat(num(f.get("statementGap"))).isEqualByComparingTo("-50");
        assertThat((List<?>) detail.get("payments")).hasSize(1);
        assertThat((List<?>) detail.get("unrecorded")).hasSize(1);
        assertThat(((Map<?, ?>) detail.get("can")).get("finalise")).isEqualTo(true);

        command(finance, BANKING + "/reconciliations/" + rec + "/finalise", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("must be zero")));
        // Only one reconciliation in progress per account; none in the future.
        command(
                        finance,
                        BANKING + "/accounts/" + account + "/reconciliations",
                        new BankingCommands.Reconciliation(today.minusDays(1).toString(), null))
                .andExpect(status().isConflict());
        command(
                        finance,
                        BANKING + "/reconciliations/" + rec,
                        new BankingCommands.Reconciliation(today.plusDays(1).toString(), null))
                .andExpect(status().isConflict());

        // Without a declared balance the statement lines give 4,750 and the difference is zero.
        command(finance, BANKING + "/reconciliations/" + rec, new BankingCommands.Reconciliation(end, null))
                .andExpect(status().isOk());
        command(finance, BANKING + "/reconciliations/" + rec + "/finalise", null, "key-fin-0001")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FINALISED"));
        command(finance, BANKING + "/reconciliations/" + rec + "/finalise", null, "key-fin-0001")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FINALISED"));
        var stored = row("SELECT * FROM bank_reconciliations WHERE tenant_id=? AND id=?", t, rec);
        assertThat(num(stored.get("difference"))).isEqualByComparingTo("0");
        assertThat(num(stored.get("unpresented_payments"))).isEqualByComparingTo("800");
        assertThat(count(
                        "SELECT COUNT(*) FROM bank_reconciliation_items WHERE tenant_id=? AND reconciliation_id=?",
                        t,
                        rec))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM bank_matches WHERE tenant_id=? AND reconciliation_id=?", t, rec))
                .isEqualTo(2);
        var frozen = get(finance, BANKING + "/reconciliations/" + rec);
        assertThat(frozen.get("frozen")).isEqualTo(true);
        assertThat(((Map<?, ?>) frozen.get("can")).get("reopen")).isEqualTo(false);
        assertThat(((Map<?, ?>) get(admin, BANKING + "/reconciliations/" + rec).get("can")).get("reopen"))
                .isEqualTo(true);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_RECONCILIATION_FINALISED'",
                        t))
                .isEqualTo(1);
        // EP-1b: the lock names the reconciliation and records its status before and after.
        assertThat(row("""
                        SELECT entity_type,entity_id,changes->'before'->>'status' AS before,changes->'after'->>'status' AS after
                        FROM audit_events WHERE tenant_id=? AND action='BANK_RECONCILIATION_FINALISED'""", t))
                .containsEntry("entity_type", "BANK_RECONCILIATION")
                .containsEntry("entity_id", rec)
                .containsEntry("before", "OPEN")
                .containsEntry("after", "FINALISED");

        // The CSV report is audited.
        query(finance, BANKING + "/reconciliations/" + rec + "/export")
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("Unpresented payment")))
                .andExpect(content().string(Matchers.containsString("Difference")));
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_RECONCILIATION_EXPORTED'",
                        t))
                .isEqualTo(1);
        // An empty reconciliation is deletable while open; a finalised one is not.
        command(finance, BANKING + "/reconciliations/" + rec + "/delete", null).andExpect(status().isConflict());
    }

    @Test
    void lockedLinesRefuseUnmatchReversalAndReimportUntilAnAdminReopens() throws Exception {
        scenario();
        String rec = create(today.minusDays(2).toString(), null);
        command(finance, BANKING + "/reconciliations/" + rec + "/finalise", null)
                .andExpect(status().isOk());

        String match = str(
                row(
                        "SELECT match_id FROM bank_statement_lines WHERE tenant_id=? AND description='DEPOSIT RCT-0001'",
                        t),
                "match_id");
        command(finance, BANKING + "/matches/" + match + "/unmatch", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("reopen")));
        String entry = str(row("SELECT entry_id FROM journal_lines WHERE id=?", rct), "entry_id");
        var reverse = new AccountingCommands.Reverse(today.toString(), "Receipt bounced back");
        command(admin, "/api/accounting/entries/" + entry + "/reverse", reverse)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("reconcil")));
        // The database refuses direct edits too.
        assertThatThrownBy(() -> update("DELETE FROM bank_matches WHERE id=?", match))
                .hasMessageContaining("finalised bank reconciliation");
        assertThatThrownBy(() -> update("UPDATE bank_statement_lines SET match_id=NULL WHERE match_id=?", match))
                .hasMessageContaining("reopen");
        // Rows inside the reconciled period are skipped on import.
        var preview = json(command(
                        finance,
                        BANKING + "/accounts/" + account + "/imports/preview",
                        statement(signed(false), csv(today.minusDays(12) + ";LATE ROW;;10.00")))
                .andExpect(status().isOk()));
        assertThat(((Map<?, ?>) preview.get("skippedByReason")).get("RECONCILED"))
                .isEqualTo(1);
        // The opening balance is fixed after a finalisation.
        command(
                        finance,
                        BANKING + "/accounts/" + account,
                        new BankingCommands.AccountUpdate("Test Bank", null, opening.toString(), BigDecimal.TEN, true))
                .andExpect(status().isConflict());

        // Only an ADMIN reopens, with a reason.
        var reason = new BankingCommands.Reason("Receipt bounced after the statement");
        command(finance, BANKING + "/reconciliations/" + rec + "/reopen", reason)
                .andExpect(status().isForbidden());
        command(admin, BANKING + "/reconciliations/" + rec + "/reopen", reason, "key-re-0001")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.version").value(2));
        assertThat(count("SELECT COUNT(*) FROM bank_matches WHERE tenant_id=? AND reconciliation_id IS NOT NULL", t))
                .isZero();
        assertThat(row("SELECT reopen_reason FROM bank_reconciliations WHERE id=?", rec)
                        .get("reopen_reason"))
                .isEqualTo("Receipt bounced after the statement");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_RECONCILIATION_REOPENED'",
                        t))
                .isEqualTo(1);
        // The version-1 snapshot is kept; reversal and unmatch work again; a reopened reconciliation is not deleted.
        assertThat(count("SELECT COUNT(*) FROM bank_reconciliation_items WHERE reconciliation_id=? AND version=1", rec))
                .isEqualTo(2);
        command(finance, BANKING + "/reconciliations/" + rec + "/delete", null).andExpect(status().isConflict());
        command(admin, "/api/accounting/entries/" + entry + "/reverse", reverse).andExpect(status().isOk());
        command(finance, BANKING + "/matches/" + match + "/unmatch", null).andExpect(status().isOk());
    }

    @Test
    void aFinaliserWhoRecordedAdjustmentsNeedsASecondPerson() throws Exception {
        scenario();
        journalApproval(false);
        String charge = statementLine(account, "SERVICE CHARGE");
        String journal = str(
                json(command(
                                finance,
                                BANKING + "/statement-lines/" + charge + "/journal",
                                new BankingCommands.LineJournal("CHARGE", null, null, null))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.matched").value(true))),
                "journalId");
        String rec = create(today.minusDays(2).toString(), null);
        var detail = get(finance, BANKING + "/reconciliations/" + rec);
        assertThat((List<?>) detail.get("unrecorded")).isEmpty();
        assertThat((List<?>) detail.get("adjustments")).hasSize(1);

        command(finance, BANKING + "/reconciliations/" + rec + "/finalise", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        // Frozen while awaiting approval: no unmatching, no new imports.
        String match = str(row("SELECT match_id FROM bank_statement_lines WHERE id=?", charge), "match_id");
        command(finance, BANKING + "/matches/" + match + "/unmatch", null).andExpect(status().isConflict());
        command(finance, BANKING + "/reconciliations/" + rec + "/approve", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("different authorized person")));
        assertThat(((Map<?, ?>) get(finance2, BANKING + "/reconciliations/" + rec)
                                .get("can"))
                        .get("approve"))
                .isEqualTo(true);
        // Returned, then submitted again and approved by the second person.
        command(finance2, BANKING + "/reconciliations/" + rec + "/return", new BankingCommands.Reason("Check the fee"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"));
        command(finance, BANKING + "/reconciliations/" + rec + "/finalise", null)
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        command(finance2, BANKING + "/reconciliations/" + rec + "/approve", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FINALISED"));
        var stored = row("SELECT * FROM bank_reconciliations WHERE id=?", rec);
        assertThat(stored.get("approved_by")).isEqualTo(finance2.id());
        assertThat(stored.get("submitted_by")).isEqualTo(finance.id());
        // The posted charge journal is locked against reversal.
        String entry = str(row("SELECT entry_id FROM manual_journals WHERE id=?", journal), "entry_id");
        command(
                        admin,
                        "/api/accounting/entries/" + entry + "/reverse",
                        new AccountingCommands.Reverse(today.toString(), "Fee waived by the bank"))
                .andExpect(status().isConflict());

        // The next reconciliation starts after this one; a second person finalising needs no approval.
        assertThat(count("SELECT COUNT(*) FROM bank_reconciliations WHERE tenant_id=? AND status='FINALISED'", t))
                .isEqualTo(1);
        String next = create(today.toString(), null);
        command(finance2, BANKING + "/reconciliations/" + next + "/finalise", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FINALISED"));
        // The earlier one can no longer be reopened (a later one exists).
        command(admin, BANKING + "/reconciliations/" + rec + "/reopen", new BankingCommands.Reason("Try reopening"))
                .andExpect(status().isConflict());
    }

    @Test
    void anOpeningThatDoesNotAgreeWithTheBooksShowsAsDifference() throws Exception {
        account = register("250.00"); // the books hold nothing at the opening date
        importRows(account, today.minusDays(3) + ";Deposit;;100.00");
        String rec = create(today.minusDays(1).toString(), null);
        @SuppressWarnings("unchecked")
        var f = (Map<String, Object>)
                get(finance, BANKING + "/reconciliations/" + rec).get("figures");
        assertThat(num(f.get("openingDifference"))).isEqualByComparingTo("250");
        assertThat(num(f.get("difference"))).isEqualByComparingTo("250");
        command(finance, BANKING + "/reconciliations/" + rec + "/finalise", null)
                .andExpect(status().isConflict());
        // An open reconciliation that never froze anything can be deleted.
        command(finance, BANKING + "/reconciliations/" + rec + "/delete", null).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM bank_reconciliations WHERE tenant_id=?", t))
                .isZero();
    }
}
