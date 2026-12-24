package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V79 year lock with V80 bank reconciliation. Both migrations touch the journal triggers (V79 replaces
 * {@code journal_entry_open_period()}, V80 adds {@code journal_entries_bank_reconciled}) and both guard the same
 * postings, so the final database must keep the fiscal-year lock and the reconciliation locks together: a reconciled
 * line stays irreversible (also in a closed year), a posting dated in a closed year stays refused (including the charge
 * and interest journals recorded from a statement line), the year-end reopen reverses its closing journal without
 * touching the reconciliation, and a journal awaiting approval keeps blocking the close until it is approved.
 *
 * <p>The tests need dates inside the current fiscal year before today, so they are skipped in the first days of the year.
 */
class YearEndAndBankReconciliationTest extends YearEndTestSupport {
    private static final String BANKING = "/api/banking";

    @Autowired
    PlatformTransactionManager transactions;

    /** A bank movement: the journal entry and its BANK line. */
    record Movement(String entry, String line) {}

    @Test
    void aReconciledLineStaysIrreversibleAndAClosedYearStaysClosedInTheFinalDatabase() throws Exception {
        var y = previous();
        var c = current();
        assumeTrue(today.isAfter(c.start().plusDays(3)), "needs a few days of the current fiscal year before today");
        // Triggers of both migrations are on journal_entries, and the V79 function (not V24's) is installed.
        assertThat(rows("SELECT tgname FROM pg_trigger WHERE tgrelid='journal_entries'::regclass AND NOT tgisinternal"))
                .extracting(r -> str(r, "tgname"))
                .contains("journal_entries_open_period", "journal_entries_bank_reconciled");
        assertThat(str(row("SELECT pg_get_functiondef('journal_entry_open_period'::regproc) AS d"), "d"))
                .contains("fiscal_years")
                .contains("CLOSING");
        assertThat(str(row("SELECT pg_get_functiondef('refuse_reversing_reconciled_entry'::regproc) AS d"), "d"))
                .contains("bank_reconciled_entry");

        Movement old = movement(y.start().plusDays(1), "1000.00", "RCT-OLD");
        Movement fresh = movement(c.start().plusDays(1), "500.00", "RCT-NEW");
        String account = register(y.start().minusDays(1));
        importRows(
                account,
                y.start().plusDays(2) + ";DEPOSIT OLD;RCT-OLD;1000.00",
                c.start().plusDays(2) + ";DEPOSIT NEW;RCT-NEW;500.00");
        match(account, "DEPOSIT OLD", old);
        match(account, "DEPOSIT NEW", fresh);
        String number = reconcile(account, today);
        closeYear(y);
        assertThat(yearStatus(y)).isEqualTo("CLOSED");

        // Reconciliation lock (V80): refused for the line in the open year and for the one in the closed year.
        for (var movement : List.of(fresh, old)) {
            var refused = json(command(
                            admin,
                            "/api/accounting/entries/" + movement.entry() + "/reverse",
                            new AccountingCommands.Reverse(today.toString(), "Receipt bounced"))
                    .andExpect(status().isConflict()));
            assertThat(str(refused, "detail")).contains("reconciled in " + number);
        }
        // Year lock (V79): a journal dated in the closed year is refused too.
        LocalDate late = y.end().minusDays(3);
        String journal = draft(finance, late, dr("MAINTENANCE_EXPENSE", "5"), cr("BANK", "5"));
        var closed = json(command(finance, "/api/accounting/journals/" + journal + "/submit", null)
                .andExpect(status().isConflict()));
        assertThat(str(closed, "detail"))
                .isEqualTo("The fiscal year " + y.label() + " is closed; no posting can be dated " + late);
        // The database refuses both without the Java guards: each trigger still fires.
        assertThat(inTransaction(() -> directEntry(late, "SYSTEM", null)))
                .hasMessageContaining("The fiscal year " + y.label() + " is closed");
        assertThat(inTransaction(() -> directEntry(today, "REVERSAL", fresh.entry())))
                .hasMessageContaining("has bank lines reconciled in " + number);
        // Unrelated postings in the open year are not affected by either lock.
        s.journal(admin, "OPEN-YEAR", "Open year", "CASH", "BANK", bd("5"));
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference='OPEN-YEAR'", t))
                .isOne();
    }

    @Test
    void reopeningAYearWithReconciledBankLinesReversesTheClosingJournalAndKeepsTheLocks() throws Exception {
        var y = previous();
        Movement old = movement(y.start().plusDays(1), "1000.00", "RCT-OLD");
        String account = register(y.start().minusDays(1));
        importRows(account, y.start().plusDays(2) + ";DEPOSIT OLD;RCT-OLD;1000.00");
        match(account, "DEPOSIT OLD", old);
        String number = reconcile(account, today);
        closeYear(y);
        var closing = row("SELECT * FROM fiscal_year_closings WHERE tenant_id=? AND status='POSTED'", t);

        // The closing journal has no bank line, so the reconciliation does not stop the reopen from reversing it.
        var reopened = json(reopen(admin, y, "Auditor's adjustment", id()).andExpect(status().isOk()));
        assertThat(reopened).containsEntry("status", "REOPENED");
        assertThat(row("SELECT status FROM fiscal_year_closings WHERE id=?", closing.get("id")))
                .containsEntry("status", "REVERSED");
        assertThat(row(
                        "SELECT source FROM journal_entries WHERE id=(SELECT reversal_entry_id FROM fiscal_year_closings WHERE id=?)",
                        closing.get("id")))
                .containsEntry("source", "REVERSAL");
        // The reconciliation and its locks are unchanged.
        assertThat(row("SELECT status FROM bank_reconciliations WHERE tenant_id=? AND number=?", t, number))
                .containsEntry("status", "FINALISED");
        assertThat(count("SELECT COUNT(*) FROM bank_matches WHERE tenant_id=? AND reconciliation_id IS NOT NULL", t))
                .isOne();
        var refused = json(command(
                        admin,
                        "/api/accounting/entries/" + old.entry() + "/reverse",
                        new AccountingCommands.Reverse(today.toString(), "Receipt bounced"))
                .andExpect(status().isConflict()));
        assertThat(str(refused, "detail")).contains("reconciled in " + number);

        // Closing the reopened year again works with the reconciled line in it.
        prepare(finance2, y, id()).andExpect(status().isOk());
        approve(finance, y, id()).andExpect(status().isOk());
        assertThat(yearStatus(y)).isEqualTo("CLOSED");
    }

    @Test
    void bankChargeAndInterestJournalsRespectTheClosedYearThenTheClosedPeriods() throws Exception {
        var y = previous();
        var c = current();
        assumeTrue(today.isAfter(c.start().plusDays(3)), "needs a few days of the current fiscal year before today");
        Movement old = movement(y.start().plusDays(1), "1000.00", "RCT-OLD");
        String account = register(y.start().minusDays(1));
        LocalDate chargeDate = y.end().minusDays(10);
        LocalDate interestDate = y.end().minusDays(5);
        LocalDate openDate = c.start().plusDays(1);
        importRows(
                account,
                y.start().plusDays(2) + ";DEPOSIT OLD;RCT-OLD;1000.00",
                chargeDate + ";SERVICE CHARGE;SC;-50.00",
                interestDate + ";INTEREST CREDIT;INT;12.50",
                openDate + ";SERVICE CHARGE NEW;SC2;-20.00");
        match(account, "DEPOSIT OLD", old);
        closeYear(y);

        String charge = statementLine(account, "SERVICE CHARGE");
        String interest = statementLine(account, "INTEREST CREDIT");
        String fresh = statementLine(account, "SERVICE CHARGE NEW");
        String closed = "The fiscal year " + y.label() + " is closed; no posting can be dated ";
        assertThat(str(json(lineJournal(charge, "CHARGE", null).andExpect(status().isConflict())), "detail"))
                .isEqualTo(closed + chargeDate);
        assertThat(str(json(lineJournal(interest, "INTEREST", null).andExpect(status().isConflict())), "detail"))
                .isEqualTo(closed + interestDate);
        // A line of the open year cannot be dated back into the closed year either.
        assertThat(str(
                        json(lineJournal(fresh, "CHARGE", y.end().toString()).andExpect(status().isConflict())),
                        "detail"))
                .isEqualTo(closed + y.end());
        assertThat(count("SELECT COUNT(*) FROM manual_journals WHERE tenant_id=?", t))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=? AND journal_id IS NOT NULL", t))
                .isZero();

        // Reopened, the year no longer refuses by itself but its months stay closed: the period lock answers.
        reopen(admin, y, "Auditor's adjustment", id()).andExpect(status().isOk());
        assertThat(str(json(lineJournal(charge, "CHARGE", null).andExpect(status().isConflict())), "detail"))
                .isEqualTo("The financial period covering " + chargeDate + " is closed");
        assertThat(count("SELECT COUNT(*) FROM manual_journals WHERE tenant_id=?", t))
                .isZero();

        // A line of the open year records its journal; the second person approves and the line matches itself.
        var recorded = json(lineJournal(fresh, "CHARGE", null).andExpect(status().isOk()));
        assertThat(recorded).containsEntry("status", "SUBMITTED").containsEntry("matched", false);
        command(finance2, "/api/accounting/journals/" + recorded.get("journalId") + "/approve", null)
                .andExpect(status().isOk());
        assertThat(row("SELECT match_id FROM bank_statement_lines WHERE id=?", fresh)
                        .get("match_id"))
                .isNotNull();
    }

    @Test
    void aBankChargeAwaitingApprovalKeepsTheMonthAndTheYearOpenUntilItIsApproved() throws Exception {
        var y = previous();
        String account = register(y.start().minusDays(1));
        LocalDate chargeDate = y.start().plusDays(9);
        importRows(account, chargeDate + ";SERVICE CHARGE;SC;-50.00");
        String charge = statementLine(account, "SERVICE CHARGE");
        var recorded = json(lineJournal(charge, "CHARGE", null).andExpect(status().isOk()));
        assertThat(recorded).containsEntry("status", "SUBMITTED");

        // The V28 checklist of the first month refuses to close with the journal pending: so the year cannot close.
        LocalDate firstMonth = y.start().withDayOfMonth(y.start().lengthOfMonth());
        signRequired(firstMonth);
        close(finance, firstMonth, id()).andExpect(status().isConflict());
        prepare(finance2, y, id()).andExpect(status().isConflict());

        command(finance2, "/api/accounting/journals/" + recorded.get("journalId") + "/approve", null)
                .andExpect(status().isOk());
        assertThat(row("SELECT match_id FROM bank_statement_lines WHERE id=?", charge)
                        .get("match_id"))
                .isNotNull();
        closeYear(y);
        assertThat(yearStatus(y)).isEqualTo("CLOSED");
        // The posted charge is part of the closing journal: its expense moved into retained earnings.
        assertThat(decimal(
                        "SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l JOIN journal_entries e ON e.id=l.entry_id WHERE l.tenant_id=? AND l.account='BANK_CHARGES'",
                        t))
                .isEqualByComparingTo("0");
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * A MANUAL entry moving {@code amount} into (positive: income) or out of (negative: expense) BANK on {@code date}: an
     * entry no document owns, so the V24 reversal reaches the V80 lock (EP-1c refuses SYSTEM entries before it).
     */
    private Movement movement(LocalDate date, String amount, String reference) {
        BigDecimal v = new BigDecimal(amount);
        BigDecimal abs = v.abs();
        var lines = v.signum() > 0
                ? List.of(
                        new Store.JournalLine("BANK", abs, BigDecimal.ZERO, null),
                        new Store.JournalLine("SALES_REVENUE", BigDecimal.ZERO, abs, null))
                : List.of(
                        new Store.JournalLine("MAINTENANCE_EXPENSE", abs, BigDecimal.ZERO, null),
                        new Store.JournalLine("BANK", BigDecimal.ZERO, abs, null));
        String entry = s.journal(admin, reference, "Test movement " + reference, date, Store.MANUAL, null, lines);
        String line = str(
                row("SELECT id FROM journal_lines WHERE tenant_id=? AND entry_id=? AND account='BANK'", t, entry),
                "id");
        return new Movement(entry, line);
    }

    /** Registers BANK (nothing reconciled yet: opening balance 0 on {@code opening}) and returns the bank account id. */
    private String register(LocalDate opening) throws Exception {
        return str(
                json(command(
                                finance,
                                BANKING + "/accounts",
                                new BankingCommands.Account(
                                        accountId(t, "BANK"),
                                        "Test Bank",
                                        "1234 5678 9012",
                                        opening.toString(),
                                        BigDecimal.ZERO))
                        .andExpect(status().isOk())),
                "id");
    }

    /** Imports rows of {@code yyyy-MM-dd;description;reference;signed amount}. */
    private void importRows(String account, String... lines) throws Exception {
        var rows = new ArrayList<List<String>>();
        rows.add(List.of("Date", "Description", "Reference", "Amount"));
        for (String l : lines) rows.add(List.of(l.split(";", -1)));
        var mapping = new BankingCommands.Mapping(1, "yyyy-MM-dd", 0, 1, 2, "SIGNED", 3, null, null, null, ".");
        command(
                        finance,
                        BANKING + "/accounts/" + account + "/imports",
                        new BankingCommands.Import("statement.csv", mapping, rows, null, null, false))
                .andExpect(status().isOk());
    }

    private String statementLine(String account, String description) {
        return str(
                row(
                        "SELECT id FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND description=?",
                        t,
                        account,
                        description),
                "id");
    }

    private void match(String account, String description, Movement movement) throws Exception {
        command(
                        finance,
                        BANKING + "/accounts/" + account + "/matches",
                        new BankingCommands.Match(List.of(new BankingCommands.Group(
                                List.of(statementLine(account, description)),
                                List.of(movement.line()),
                                null,
                                null,
                                null))))
                .andExpect(status().isOk());
    }

    /** Creates and finalises a reconciliation as of {@code end}; returns its number. */
    private String reconcile(String account, LocalDate end) throws Exception {
        String id = str(
                json(command(
                                finance,
                                BANKING + "/accounts/" + account + "/reconciliations",
                                new BankingCommands.Reconciliation(end.toString(), null))
                        .andExpect(status().isOk())),
                "id");
        command(finance, BANKING + "/reconciliations/" + id + "/finalise", null).andExpect(status().isOk());
        return str(row("SELECT number FROM bank_reconciliations WHERE id=?", id), "number");
    }

    private org.springframework.test.web.servlet.ResultActions lineJournal(String line, String kind, String date)
            throws Exception {
        return command(
                finance,
                BANKING + "/statement-lines/" + line + "/journal",
                new BankingCommands.LineJournal(kind, null, date, null));
    }

    private Throwable inTransaction(Runnable work) {
        return catchThrowable(() -> TenantContext.run(
                t, () -> new TransactionTemplate(transactions).executeWithoutResult(status -> work.run())));
    }

    /** A direct two-line entry of {@code source} dated {@code date}; {@code reverses} is the entry it reverses. */
    private void directEntry(LocalDate date, String source, String reverses) {
        String id = id();
        update(
                "INSERT INTO journal_entries(id,tenant_id,reference,description,actor,posting_date,source,reverses_entry_id) VALUES(?,?,'DIRECT','Direct','Test',?,?,?)",
                id,
                t,
                date,
                source,
                reverses);
        update(
                "INSERT INTO journal_lines(id,tenant_id,entry_id,account,debit,credit) VALUES(?,?,?,'CASH',10,0),(?,?,?,'BANK',0,10)",
                id(),
                t,
                id,
                id(),
                t,
                id);
    }
}
