package lk.dexlanka.erp.banking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/** V50 bank accounts and statement imports: registration, preview, validation, duplicates, balances, delete. */
class BankImportTest extends BankingTestSupport {

    @Test
    void registersABankAccountKeepingOnlyTheLastFourDigits() throws Exception {
        var eligible = get(finance, BANKING + "/eligible-accounts");
        assertThat((List<?>) eligible.get("items")).extracting("code").contains("BANK").doesNotContain("CASH");
        String id = register("1000.00");
        var account = row("SELECT * FROM bank_accounts WHERE tenant_id=? AND id=?", t, id);
        assertThat(account.get("account_last4")).isEqualTo("9012");
        assertThat(account.toString()).doesNotContain("5678");
        assertThat(account.get("currency")).isEqualTo(row("SELECT currency FROM tenants WHERE id=?", t).get("currency"));
        // Registered once; no longer offered.
        command(
                        finance,
                        BANKING + "/accounts",
                        new BankingCommands.Account(bankAccountGl(), "Again", "4321", opening.toString(), BigDecimal.ONE))
                .andExpect(status().isConflict());
        assertThat((List<?>) get(finance, BANKING + "/eligible-accounts").get("items"))
                .extracting("code")
                .doesNotContain("BANK");
        // A non-bank account cannot be registered; nor an opening date in the future.
        String sales = str(row("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='SALES'", t), "id");
        command(
                        finance,
                        BANKING + "/accounts",
                        new BankingCommands.Account(sales, "Wrong", "1111", opening.toString(), BigDecimal.ZERO))
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_ACCOUNT_REGISTERED'", t))
                .isEqualTo(1);
        var listed = get(finance, BANKING + "/accounts");
        assertThat((List<?>) listed.get("items")).hasSize(1);
    }

    @Test
    void previewValidatesWithoutStoringAndImportIsIdempotent() throws Exception {
        String account = register("1000.00");
        var body = statement(
                signed(true),
                csv(
                        today.minusDays(10) + ";Deposit A;RCT-1;5,000.00;6,000.00",
                        today.minusDays(9) + ";Cheque 1001;1001;-1,200.00;4,800.00",
                        today.minusDays(9) + ";Balance b/f;;0.00;4,800.00"));
        var preview = json(command(finance, BANKING + "/accounts/" + account + "/imports/preview", body)
                .andExpect(status().isOk()));
        assertThat(preview.get("ok")).isEqualTo(true);
        assertThat(preview.get("importable")).isEqualTo(2);
        assertThat(((Map<?, ?>) preview.get("skippedByReason")).get("ZERO")).isEqualTo(1);
        assertThat(num(preview.get("openingBalance"))).isEqualByComparingTo("1000");
        assertThat(num(preview.get("closingBalance"))).isEqualByComparingTo("4800");
        assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=?", t)).isZero();

        String path = BANKING + "/accounts/" + account + "/imports";
        var first = json(command(finance, path, body, "import-1").andExpect(status().isOk()));
        var retry = json(command(finance, path, body, "import-1").andExpect(status().isOk()));
        assertThat(retry).isEqualTo(first);
        assertThat(first.get("imported")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=?", t)).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_STATEMENT_IMPORTED'", t))
                .isEqualTo(1);
        var imp = row("SELECT * FROM bank_statement_imports WHERE tenant_id=?", t);
        assertThat(imp.get("balance_source")).isEqualTo("RUNNING");
        assertThat(num(imp.get("closing_balance"))).isEqualByComparingTo("4800");

        // The same file under a new key: every row is a duplicate, nothing new to import.
        command(finance, path, body, "import-2")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("2 already imported")));
        // An overlapping file imports only its new rows; the duplicates are reported.
        var overlap = json(command(
                                finance,
                                path,
                                statement(
                                        signed(true),
                                        csv(
                                                today.minusDays(9) + ";Cheque 1001;1001;-1,200.00;4,800.00",
                                                today.minusDays(8) + ";Transfer in;TRF;200.00;5,000.00")),
                                "import-3")
                        .andExpect(status().isOk()));
        assertThat(overlap.get("imported")).isEqualTo(1);
        assertThat(overlap.get("duplicates")).isEqualTo(1);
        // Two genuinely identical bank transactions in one file are both kept (multiset, not set).
        var twins = json(command(
                                finance,
                                path,
                                statement(
                                        signed(false),
                                        csv(
                                                today.minusDays(7) + ";ATM fee;;-25.00",
                                                today.minusDays(7) + ";ATM fee;;-25.00")),
                                "import-4")
                        .andExpect(status().isOk()));
        assertThat(twins.get("imported")).isEqualTo(2);
    }

    @Test
    void refusesBadRowsBalancesAndFutureDates() throws Exception {
        String account = register("1000.00");
        String path = BANKING + "/accounts/" + account + "/imports";
        // A running balance that does not follow.
        command(
                        finance,
                        path,
                        statement(
                                signed(true),
                                csv(
                                        today.minusDays(5) + ";A;;100.00;1,100.00",
                                        today.minusDays(4) + ";B;;100.00;1,250.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("running balance is 1,250.00")));
        // Declared closing balance that the lines do not reach.
        command(
                        finance,
                        path,
                        new BankingCommands.Import(
                                "s.csv",
                                signed(false),
                                csv(today.minusDays(5) + ";A;;100.00"),
                                new BigDecimal("1000"),
                                new BigDecimal("1200"),
                                false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("not the closing balance")));
        // A bad date and a future date.
        var preview = json(command(
                                finance,
                                path + "/preview",
                                statement(
                                        signed(false),
                                        csv("31/12/2026;A;;1.00", today.plusDays(1) + ";B;;1.00")))
                        .andExpect(status().isOk()));
        assertThat(preview.get("ok")).isEqualTo(false);
        assertThat((List<?>) preview.get("errors")).hasSize(2);
        // Rows on or before the opening date are skipped, not errors.
        var before = json(command(
                                finance,
                                path + "/preview",
                                statement(signed(false), csv(opening + ";Old;;5.00", today + ";New;;5.00")))
                        .andExpect(status().isOk()));
        assertThat(((Map<?, ?>) before.get("skippedByReason")).get("BEFORE_OPENING")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM bank_statement_imports WHERE tenant_id=?", t)).isZero();
    }

    @Test
    void savesTheMappingAsTemplateAndDeletesAnImportOnlyWhileUnmatched() throws Exception {
        String account = register("0");
        String ledger = bankLine(today.minusDays(3), "500.00", "RCT-9");
        var body = new BankingCommands.Import(
                "s.csv",
                signed(false),
                csv(today.minusDays(3) + ";Deposit;RCT-9;500.00", today.minusDays(2) + ";Fee;;-10.00"),
                null,
                null,
                true);
        String imp = str(
                json(command(finance, BANKING + "/accounts/" + account + "/imports", body)
                        .andExpect(status().isOk())),
                "id");
        var detail = get(finance, BANKING + "/accounts/" + account);
        assertThat(((Map<?, ?>) detail.get("importTemplate")).get("dateFormat")).isEqualTo("yyyy-MM-dd");

        String line = statementLine(account, "Deposit");
        command(finance, BANKING + "/accounts/" + account + "/matches", group(List.of(line), List.of(ledger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches[0].kind").value("MANUAL"));
        var reason = new BankingCommands.Reason("Wrong file imported");
        command(finance, BANKING + "/imports/" + imp + "/delete", reason)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("matched")));
        String matchId = str(row("SELECT match_id FROM bank_statement_lines WHERE tenant_id=? AND id=?", t, line), "match_id");
        command(finance, BANKING + "/matches/" + matchId + "/unmatch", null).andExpect(status().isOk());
        command(finance, BANKING + "/imports/" + imp + "/delete", reason).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=?", t)).isZero();
        assertThat(row("SELECT status FROM bank_statement_imports WHERE tenant_id=? AND id=?", t, imp).get("status"))
                .isEqualTo("DELETED");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_STATEMENT_IMPORT_DELETED'",
                        t))
                .isEqualTo(1);
        // After deleting, the same file imports again.
        command(finance, BANKING + "/accounts/" + account + "/imports", body).andExpect(status().isOk());
    }
}
