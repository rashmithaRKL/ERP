package lk.dexlanka.erp.banking;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.admin.AdminCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.BeforeEach;

/**
 * Shared fixture for the V80 bank reconciliation tests: a fresh tenant (standard chart incl. BANK, BANK_CHARGES and
 * INTEREST_INCOME), an ADMIN, two FINANCE users and a PLANNER, helpers that post bank movements, register BANK with an
 * opening date 30 days back, and build statement CSV rows.
 */
abstract class BankingTestSupport extends IntegrationTestBase {
    static final String BANKING = "/api/banking";

    TestTenant tenant;
    String t;
    Actor admin, finance, finance2, planner;
    LocalDate today;
    LocalDate opening;

    @BeforeEach
    void bankingFixture() {
        tenant = createTenant("Bank fixture");
        t = tenant.id();
        admin = createUser(t, "ADMIN");
        finance = createUser(t, "FINANCE");
        finance2 = createUser(t, "FINANCE");
        planner = createUser(t, "PLANNER");
        today = Store.today();
        opening = today.minusDays(30);
    }

    /**
     * Posts a MANUAL entry moving {@code amount} into (positive) or out of BANK on {@code date}; returns the BANK line id.
     * No document owns it, so a V24 reversal reaches the V80 reconciliation lock (EP-1c refuses SYSTEM entries first).
     */
    String bankLine(LocalDate date, String amount, String reference) {
        BigDecimal v = new BigDecimal(amount);
        BigDecimal abs = v.abs();
        var lines = v.signum() > 0
                ? List.of(
                        new Store.JournalLine("BANK", abs, BigDecimal.ZERO, null),
                        new Store.JournalLine("OPENING_EQUITY", BigDecimal.ZERO, abs, null))
                : List.of(
                        new Store.JournalLine("UTILITIES_X", abs, BigDecimal.ZERO, null),
                        new Store.JournalLine("BANK", BigDecimal.ZERO, abs, null));
        if (v.signum() < 0) ensureExpense();
        String entry = s.journal(admin, reference, "Test movement " + reference, date, Store.MANUAL, null, lines);
        return str(
                row("SELECT id FROM journal_lines WHERE tenant_id=? AND entry_id=? AND account='BANK'", t, entry),
                "id");
    }

    private void ensureExpense() {
        if (count("SELECT COUNT(*) FROM gl_accounts WHERE tenant_id=? AND code='UTILITIES_X'", t) == 0)
            update(
                    "INSERT INTO gl_accounts(id,tenant_id,code,name,type) VALUES(?,?,'UTILITIES_X','Utilities','EXPENSE')",
                    id(),
                    t);
    }

    String bankAccountGl() {
        return str(row("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='BANK'", t), "id");
    }

    /** Registers BANK (opening balance {@code openingBalance} on {@link #opening}) through the API. */
    String register(String openingBalance) throws Exception {
        return str(
                json(command(
                                finance,
                                BANKING + "/accounts",
                                new BankingCommands.Account(
                                        bankAccountGl(),
                                        "Test Bank",
                                        "1234 5678 9012",
                                        opening.toString(),
                                        new BigDecimal(openingBalance)))
                        .andExpect(status().isOk())),
                "id");
    }

    /** Header + rows of yyyy-MM-dd,description,reference,signed amount[,balance]. */
    static BankingCommands.Mapping signed(boolean balance) {
        return new BankingCommands.Mapping(1, "yyyy-MM-dd", 0, 1, 2, "SIGNED", 3, null, null, balance ? 4 : null, ".");
    }

    static List<List<String>> csv(String... lines) {
        var out = new ArrayList<List<String>>();
        out.add(List.of("Date", "Description", "Reference", "Amount", "Balance"));
        for (String l : lines) out.add(List.of(l.split(";", -1)));
        return out;
    }

    static BankingCommands.Import statement(BankingCommands.Mapping mapping, List<List<String>> rows) {
        return new BankingCommands.Import("statement.csv", mapping, rows, null, null, false);
    }

    /** Imports through the API and returns the response. */
    Map<String, Object> importRows(String account, String... lines) throws Exception {
        return json(
                command(finance, BANKING + "/accounts/" + account + "/imports", statement(signed(false), csv(lines)))
                        .andExpect(status().isOk()));
    }

    /** The statement line id of {@code account} with this description. */
    String statementLine(String account, String description) {
        return str(
                row(
                        "SELECT id FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND description=?",
                        t,
                        account,
                        description),
                "id");
    }

    static BankingCommands.Match group(List<String> statement, List<String> ledger) {
        return new BankingCommands.Match(List.of(new BankingCommands.Group(statement, ledger, null, null, null)));
    }

    static BigDecimal num(Object value) {
        return new BigDecimal(String.valueOf(value));
    }

    Map<String, Object> get(Actor who, String path) throws Exception {
        return json(query(who, path).andExpect(status().isOk()));
    }

    /** MANUAL_JOURNAL policy: every journal needs a second person (default) or none ({@code false}). */
    void journalApproval(boolean required) throws Exception {
        command(
                        admin,
                        "/api/admin/approval-policies/MANUAL_JOURNAL",
                        new AdminCommands.Policy(required, null, required ? List.of("FINANCE") : List.of()))
                .andExpect(status().isOk());
    }
}
