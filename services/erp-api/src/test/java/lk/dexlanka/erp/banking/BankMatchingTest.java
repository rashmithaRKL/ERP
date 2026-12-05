package lk.dexlanka.erp.banking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.accounting.AccountingCommands;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * V50 matching: suggestions (never saved by themselves), confirming them, manual one-to-many and many-to-one with exact
 * sums, unmatching, idempotent retries, and charge/interest journals through the manual-journal approval policy.
 */
class BankMatchingTest extends BankingTestSupport {

    @Test
    void suggestsDeterministicallyAndConfirmsOnlyWhenAsked() throws Exception {
        String account = register("0");
        String rct = bankLine(today.minusDays(20), "5000.00", "RCT-2026-0001");
        String pay = bankLine(today.minusDays(15), "-1200.00", "PAY-2026-0001");
        importRows(
                account,
                today.minusDays(19) + ";CEFT CREDIT CUSTOMER;RCT-2026-0001;5000.00",
                today.minusDays(14) + ";CHEQUE 004512;;-1200.00",
                today.minusDays(10) + ";SERVICE CHARGE;;-50.00");
        var suggestions = get(finance, BANKING + "/accounts/" + account + "/suggestions");
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) suggestions.get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0))
                .containsEntry("ledgerLineId", rct)
                .containsEntry("rule", "AMOUNT_REFERENCE")
                .containsEntry("score", 99);
        assertThat(items.get(1))
                .containsEntry("ledgerLineId", pay)
                .containsEntry("rule", "AMOUNT_DATE")
                .containsEntry("score", 68);
        assertThat(str(items.get(1), "explanation")).contains("1 day apart");
        assertThat(get(finance, BANKING + "/accounts/" + account + "/suggestions"))
                .isEqualTo(suggestions);
        // Nothing is matched until the user confirms.
        assertThat(count("SELECT COUNT(*) FROM bank_matches WHERE tenant_id=?", t))
                .isZero();
        // A narrower window drops the date rule.
        assertThat((List<?>) get(finance, BANKING + "/accounts/" + account + "/suggestions?days=0")
                        .get("items"))
                .hasSize(1);

        var confirm = new BankingCommands.Match(items.stream()
                .map(i -> new BankingCommands.Group(
                        List.of(str(i, "statementLineId")),
                        List.of(str(i, "ledgerLineId")),
                        "SUGGESTED",
                        str(i, "explanation"),
                        (Integer) i.get("score")))
                .toList());
        String path = BANKING + "/accounts/" + account + "/matches";
        var first = json(command(finance, path, confirm, "key-confirm-0001").andExpect(status().isOk()));
        assertThat(json(command(finance, path, confirm, "key-confirm-0001").andExpect(status().isOk())))
                .isEqualTo(first);
        assertThat(count("SELECT COUNT(*) FROM bank_matches WHERE tenant_id=? AND kind='SUGGESTED'", t))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_LINES_MATCHED'", t))
                .isEqualTo(1);
        // Matched lines are matched once.
        command(finance, path, confirm, "key-confirm-0002")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("already matched")));
        assertThat((List<?>) get(finance, BANKING + "/accounts/" + account + "/suggestions")
                        .get("items"))
                .isEmpty();
        var unmatched = get(finance, BANKING + "/accounts/" + account + "/statement-lines?status=unmatched");
        assertThat((List<?>) unmatched.get("items")).hasSize(1);
        var candidates = get(finance, BANKING + "/accounts/" + account + "/candidates?status=matched");
        assertThat((List<?>) candidates.get("items")).hasSize(2);
    }

    @Test
    void matchesOneToManyAndManyToOneOnlyWhenTheSumsAreEqual() throws Exception {
        String account = register("0");
        String a = bankLine(today.minusDays(9), "1000.00", "RCT-A");
        String b = bankLine(today.minusDays(9), "2000.00", "RCT-B");
        String c = bankLine(today.minusDays(6), "-500.00", "PAY-C");
        importRows(
                account,
                today.minusDays(8) + ";Deposit of two cheques;;3000.00",
                today.minusDays(5) + ";Part 1;;-300.00",
                today.minusDays(5) + ";Part 2;;-200.00");
        String deposit = statementLine(account, "Deposit of two cheques");
        String part1 = statementLine(account, "Part 1");
        String part2 = statementLine(account, "Part 2");
        String path = BANKING + "/accounts/" + account + "/matches";

        command(finance, path, group(List.of(deposit), List.of(a)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("do not add up")));
        command(finance, path, group(List.of(deposit, part1), List.of(a, c)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("several")));
        command(finance, path, group(List.of(deposit), List.of(a, b)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches[0].ledgerLines").value(2));
        @SuppressWarnings("unchecked")
        var created = (List<Map<String, Object>>) json(command(finance, path, group(List.of(part1, part2), List.of(c)))
                        .andExpect(status().isOk()))
                .get("matches");
        String many = str(created.getFirst(), "id");
        assertThat(row("SELECT * FROM bank_matches WHERE tenant_id=? AND id=?", t, many)
                        .get("cleared_on")
                        .toString())
                .isEqualTo(today.minusDays(5).toString());
        assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=? AND match_id=?", t, many))
                .isEqualTo(2);

        // Unmatch frees every line of the group; a retry with the same key answers the same.
        command(finance, BANKING + "/matches/" + many + "/unmatch", null, "key-un-0001")
                .andExpect(status().isOk());
        command(finance, BANKING + "/matches/" + many + "/unmatch", null, "key-un-0001")
                .andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=? AND match_id IS NULL", t))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM bank_match_ledger_lines WHERE tenant_id=? AND journal_line_id=?", t, c))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_LINES_UNMATCHED'", t))
                .isEqualTo(1);
    }

    @Test
    void ledgerLinesOfOtherAccountsOrBeforeTheOpeningCannotBeMatched() throws Exception {
        String old = bankLine(opening, "100.00", "OLD-1");
        String account = register("100.00");
        importRows(account, today.minusDays(2) + ";Late credit;;100.00");
        String line = statementLine(account, "Late credit");
        command(finance, BANKING + "/accounts/" + account + "/matches", group(List.of(line), List.of(old)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("opening date")));
        String cashLine = str(
                row("SELECT l.id FROM journal_lines l WHERE l.tenant_id=? AND l.account='OPENING_EQUITY' LIMIT 1", t),
                "id");
        command(finance, BANKING + "/accounts/" + account + "/matches", group(List.of(line), List.of(cashLine)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("is not on account")));
    }

    @Test
    void chargeAndInterestJournalsFollowTheApprovalPolicyAndMatchWhenPosted() throws Exception {
        String account = register("0");
        importRows(
                account,
                today.minusDays(4) + ";SERVICE CHARGE SMS;SC-11;-350.00",
                today.minusDays(3) + ";INTEREST CREDIT;INT-11;1245.60");
        String charge = statementLine(account, "SERVICE CHARGE SMS");
        String interest = statementLine(account, "INTEREST CREDIT");

        // Wrong direction is refused.
        command(
                        finance,
                        BANKING + "/statement-lines/" + interest + "/journal",
                        new BankingCommands.LineJournal("CHARGE", null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("money in")));

        // Default policy: a second person approves the journal; the line is matched once it posts.
        var created = json(command(
                        finance,
                        BANKING + "/statement-lines/" + charge + "/journal",
                        new BankingCommands.LineJournal("CHARGE", null, null, null),
                        "key-jv-0001")
                .andExpect(status().isOk()));
        assertThat(created).containsEntry("status", "SUBMITTED").containsEntry("matched", false);
        assertThat(json(command(
                                finance,
                                BANKING + "/statement-lines/" + charge + "/journal",
                                new BankingCommands.LineJournal("CHARGE", null, null, null),
                                "key-jv-0001")
                        .andExpect(status().isOk())))
                .isEqualTo(created);
        String journal = str(created, "journalId");
        var lines = rows(
                "SELECT account,debit,credit FROM journal_lines l JOIN manual_journals j ON j.tenant_id=l.tenant_id AND j.entry_id=l.entry_id WHERE j.id=?",
                journal);
        assertThat(lines).isEmpty(); // not posted yet
        assertThat(row("SELECT match_id FROM bank_statement_lines WHERE tenant_id=? AND id=?", t, charge)
                        .get("match_id"))
                .isNull();
        // A second journal for the same line is refused while the first stands.
        command(
                        finance,
                        BANKING + "/statement-lines/" + charge + "/journal",
                        new BankingCommands.LineJournal("CHARGE", null, null, null))
                .andExpect(status().isConflict());
        command(finance, "/api/accounting/journals/" + journal + "/approve", null)
                .andExpect(status().isConflict());
        command(finance2, "/api/accounting/journals/" + journal + "/approve", null)
                .andExpect(status().isOk());
        var matched = row(
                "SELECT m.* FROM bank_statement_lines l JOIN bank_matches m ON m.tenant_id=l.tenant_id AND m.id=l.match_id WHERE l.tenant_id=? AND l.id=?",
                t,
                charge);
        assertThat(matched.get("kind")).isEqualTo("JOURNAL");
        assertThat(matched.get("score")).isEqualTo(100);
        assertThat(matched.get("created_by")).isEqualTo(finance2.id());
        assertThat(num(row(
                                "SELECT COALESCE(SUM(debit-credit),0) AS b FROM journal_lines WHERE tenant_id=? AND account='BANK_CHARGES'",
                                t)
                        .get("b")))
                .isEqualByComparingTo("350");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_LINE_MATCHED_BY_JOURNAL'",
                        t))
                .isEqualTo(1);

        // Without approval the interest journal posts and matches at once.
        journalApproval(false);
        command(
                        finance,
                        BANKING + "/statement-lines/" + interest + "/journal",
                        new BankingCommands.LineJournal("INTEREST", null, null, "Interest for November"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.matched").value(true));
        assertThat(num(row(
                                "SELECT COALESCE(SUM(credit-debit),0) AS b FROM journal_lines WHERE tenant_id=? AND account='INTEREST_INCOME'",
                                t)
                        .get("b")))
                .isEqualByComparingTo("1245.60");
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='BANK_JOURNAL_CREATED'", t))
                .isEqualTo(2);
    }

    @Test
    void aCancelledJournalFreesTheLineAndClosedPeriodsRefuseJournals() throws Exception {
        String account = register("0");
        importRows(account, today.minusDays(10) + ";ATM FEE;;-25.00", today.minusDays(2) + ";SMS FEE;;-15.00");
        String atm = statementLine(account, "ATM FEE");
        String sms = statementLine(account, "SMS FEE");
        String journal = str(
                json(command(
                                finance,
                                BANKING + "/statement-lines/" + sms + "/journal",
                                new BankingCommands.LineJournal("CHARGE", null, null, null))
                        .andExpect(status().isOk())),
                "journalId");
        command(
                        finance,
                        "/api/accounting/journals/" + journal + "/cancel",
                        new AccountingCommands.Reason("Bank refunded the fee"))
                .andExpect(status().isOk());
        assertThat(row("SELECT journal_id FROM bank_statement_lines WHERE id=?", sms)
                        .get("journal_id"))
                .isNull();

        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t, today.minusDays(8));
        command(
                        finance,
                        BANKING + "/statement-lines/" + atm + "/journal",
                        new BankingCommands.LineJournal("CHARGE", null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("closed")));
        // Dated into the open period instead, it is accepted.
        command(
                        finance,
                        BANKING + "/statement-lines/" + atm + "/journal",
                        new BankingCommands.LineJournal(
                                "CHARGE", null, today.minusDays(1).toString(), null))
                .andExpect(status().isOk());
    }
}
