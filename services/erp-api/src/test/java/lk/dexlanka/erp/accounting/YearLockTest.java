package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V79 year lock: the one posting guard ({@code Store#openPeriod} / {@code Store#journal} and the {@code
 * journal_entries_open_period} trigger) refuses every posting dated in a CLOSED fiscal year, whichever feature posts it,
 * and lets only a CLOSING entry (and its reversal) post into closed periods, on a fiscal year's last day.
 */
class YearLockTest extends YearEndTestSupport {
    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void aClosedYearRefusesPostingsFromEveryPath() throws Exception {
        var y = current();
        String journal = draft(finance, today, dr("MAINTENANCE_EXPENSE", "10"), cr("BANK", "10"));
        String payment = supplierPayment(today, "60");
        String po = str(
                json(command(
                                planner,
                                "/api/purchases",
                                new ProcurementCommands.Purchase(supplier, resin, bd("5"), bd("4"), today.toString()))
                        .andExpect(status().isOk())),
                "id");
        command(admin, "/api/purchases/" + po + "/approve", null).andExpect(status().isOk());
        lockCurrentYear();
        String message = "The fiscal year " + y.label() + " is closed; no posting can be dated " + today;

        // Manual journal.
        assertThat(str(
                        json(command(finance, "/api/accounting/journals/" + journal + "/submit", null)
                                .andExpect(status().isConflict())),
                        "detail"))
                .isEqualTo(message);
        // Receivables: a customer receipt.
        assertThatThrownBy(() -> customerAdvance(today, "100")).hasMessageContaining(message);
        // Payables: a supplier payment.
        assertThatThrownBy(() -> {
                    payments.submit(finance, payment, id());
                    payments.approve(finance2, payment, id());
                })
                .hasMessageContaining(message);
        // Inventory: a purchase receipt and opening stock; manufacturing and the other system postings use the same
        // dated-today journal.
        var receipt = json(command(
                        warehouse,
                        "/api/purchases/" + po + "/receive",
                        new ProcurementCommands.Receive(bd("5"), tenant.rawWarehouse(), "LOT-LOCK"))
                .andExpect(status().isConflict()));
        assertThat(str(receipt, "detail")).isEqualTo(message);
        assertThatThrownBy(() -> openingResin("4", "25")).hasMessageContaining(message);
        assertThatThrownBy(() -> s.journal(admin, "MO-1", "Production output", "FG_INVENTORY", "WIP", bd("12.50")))
                .hasMessageContaining(message);
        // The database refuses it whatever the source.
        for (String source : List.of(Store.SYSTEM, Store.MANUAL, Store.CLOSING))
            assertThat(inTransaction(() -> entry(today.toString(), source)))
                    .as(source)
                    .hasMessageContaining("The fiscal year " + y.label() + " is closed");
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t))
                .isZero();

        // After the year it posts; another workspace is not affected.
        s.journal(admin, "NEXT", "Next year", "CASH", "BANK", bd("5"), y.end().plusDays(1));
        var other = createTenant("Unlocked ledger");
        var otherAdmin = createUser(other.id(), "ADMIN");
        s.journal(otherAdmin, "OTHER", "Other workspace", "CASH", "BANK", bd("5"));
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", other.id()))
                .isOne();
    }

    @Test
    void onlyAClosingEntryAndItsReversalPostIntoClosedPeriodsOnAYearEnd() {
        var y = previous();
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t, y.end());
        // Without a fiscal year ending that day, a CLOSING entry is refused.
        assertThat(inTransaction(() -> entry(y.end().toString(), Store.CLOSING)))
                .hasMessageContaining("A year-end closing entry is dated on the last day of a fiscal year");
        update(
                "INSERT INTO fiscal_years(id,tenant_id,label,start_date,end_date) VALUES(?,?,?,?,?)",
                id(),
                t,
                y.label(),
                y.start(),
                y.end());
        // Other entries keep the period lock (Java and database); a CLOSING entry on another day is refused.
        assertThat(inTransaction(() -> entry(y.end().toString(), Store.SYSTEM)))
                .hasMessageContaining("The financial period covering " + y.end() + " is closed");
        assertThatThrownBy(() -> s.journal(admin, "LATE", "Late", "CASH", "BANK", bd("5"), y.end()))
                .hasMessageContaining("The financial period covering " + y.end() + " is closed");
        assertThat(inTransaction(() -> entry(y.end().minusDays(1).toString(), Store.CLOSING)))
                .hasMessageContaining("A year-end closing entry is dated on the last day of a fiscal year");

        var lines = List.of(
                new Store.JournalLine("SALES_REVENUE", bd("10"), BigDecimal.ZERO, null),
                new Store.JournalLine("RETAINED_EARNINGS", BigDecimal.ZERO, bd("10"), null));
        String closing = s.journal(admin, "YE", "Closing", y.end(), Store.CLOSING, null, lines);
        var reversed = List.of(
                new Store.JournalLine("SALES_REVENUE", BigDecimal.ZERO, bd("10"), null),
                new Store.JournalLine("RETAINED_EARNINGS", bd("10"), BigDecimal.ZERO, null));
        String reversal = s.journal(admin, "YE", "Reversal", y.end(), Store.REVERSAL, closing, reversed);
        assertThat(row("SELECT source,reverses_entry_id FROM journal_entries WHERE id=?", reversal))
                .containsEntry("source", "REVERSAL")
                .containsEntry("reverses_entry_id", closing);
        // An ordinary reversal into a closed period stays refused.
        String plain = s.journal(
                admin,
                "OPEN",
                "After the period",
                "CASH",
                "BANK",
                bd("5"),
                y.end().plusDays(1));
        var plainReversal = List.of(
                new Store.JournalLine("BANK", bd("5"), BigDecimal.ZERO, null),
                new Store.JournalLine("CASH", BigDecimal.ZERO, bd("5"), null));
        assertThatThrownBy(() -> s.journal(admin, "OPEN", "Back", y.end(), Store.REVERSAL, plain, plainReversal))
                .hasMessageContaining("The financial period covering " + y.end() + " is closed");
    }

    private Throwable inTransaction(Runnable work) {
        return catchThrowable(() -> TenantContext.run(
                t, () -> new TransactionTemplate(transactions).executeWithoutResult(status -> work.run())));
    }

    /** A direct two-line entry of {@code source} dated {@code date} (Dr CASH / Cr BANK 10). */
    private void entry(String date, String source) {
        String id = id();
        update(
                "INSERT INTO journal_entries(id,tenant_id,reference,description,actor,posting_date,source) VALUES(?,?,'DIRECT','Direct','Test',?::date,?)",
                id,
                t,
                date,
                source);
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
