package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.admin.AdminCommands;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/**
 * V79 year-end close: the closing journal (amounts, order, exact decimals, zero balances), the checklist, independent
 * approval, idempotent retries, cancelling, the ledger changing before approval, reopening (ADMIN only, only the most
 * recent closed year), the start-month setting, the {@code year_end} state key, roles and tenant isolation.
 */
class YearEndCloseTest extends YearEndTestSupport {

    @Test
    void closingJournalMovesEveryIncomeAndExpenseBalanceToRetainedEarnings() throws Exception {
        var y = previous();
        posted(y.start().plusDays(10), dr("BANK", "15000.50"), cr("SALES_REVENUE", "15000.50"));
        posted(y.start().plusMonths(2), dr("SALES_RETURNS", "250.25"), cr("BANK", "250.25"));
        posted(y.end(), dr("MAINTENANCE_EXPENSE", "4000.10"), cr("BANK", "4000.10"));
        // A zero balance for the year has no closing line.
        posted(y.start().plusMonths(3), dr("ROUNDING", "12.34"), cr("BANK", "12.34"));
        posted(y.start().plusMonths(4), dr("BANK", "12.34"), cr("ROUNDING", "12.34"));
        // System postings in six decimals: closed exactly, never rounded.
        for (int i = 0; i < 3; i++)
            s.journal(
                    admin,
                    "SYS-" + i,
                    "Six decimals",
                    "MAINTENANCE_EXPENSE",
                    "BANK",
                    bd("0.333333"),
                    y.start().plusMonths(5));
        // The first day of the next year is not part of it.
        posted(y.end().plusDays(1), dr("BANK", "99.99"), cr("SALES_REVENUE", "99.99"));
        closeMonths(y);

        var preview = preview(finance, y);
        assertThat(preview).containsEntry("prepared", false).containsEntry("status", "OPEN");
        var lines = list(preview, "lines");
        assertThat(lines)
                .extracting(l -> l.get("account"))
                .containsExactly("SALES_RETURNS", "SALES_REVENUE", "MAINTENANCE_EXPENSE", "RETAINED_EARNINGS");
        assertLine(lines.get(0), "0", "250.25");
        assertLine(lines.get(1), "15000.50", "0");
        assertLine(lines.get(2), "0", "4001.099999");
        assertLine(lines.get(3), "0", "10749.150001");
        var totals = map(preview, "totals");
        assertThat(amount(totals, "income")).isEqualByComparingTo("14750.25");
        assertThat(amount(totals, "expense")).isEqualByComparingTo("4001.099999");
        assertThat(amount(totals, "profit")).isEqualByComparingTo("10749.150001");
        assertThat(amount(totals, "debit")).isEqualByComparingTo("15000.50");
        assertThat(amount(totals, "credit")).isEqualByComparingTo("15000.50");

        // Prepared: idempotent on retry, once per year.
        String key = id();
        var prepared = json(prepare(finance, y, key).andExpect(status().isOk()));
        String number = "YE-" + y.label().replace('/', '-');
        assertThat(prepared).containsEntry("status", "CLOSING").containsEntry("number", number);
        assertThat(json(prepare(finance, y, key).andExpect(status().isOk()))).isEqualTo(prepared);
        assertThat(count("SELECT COUNT(*) FROM fiscal_year_closings WHERE tenant_id=?", t))
                .isOne();
        prepare(finance2, y, id()).andExpect(status().isConflict());
        assertThat(preview(finance, y))
                .containsEntry("prepared", true)
                .containsEntry("number", number)
                .containsEntry("closingStatus", "PENDING");
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND source='CLOSING'", t))
                .isZero();

        // Independent approval: never the preparer, with the manual journals' rule and message.
        assertThat(map(year(finance, y), "actions")).containsEntry("canApprove", false);
        assertThat(map(year(finance2, y), "actions")).containsEntry("canApprove", true);
        var self = json(approve(finance, y, id()).andExpect(status().isConflict()));
        assertThat(str(self, "detail")).isEqualTo("A different authorized person must approve this document");
        String approveKey = id();
        var closed = json(approve(finance2, y, approveKey).andExpect(status().isOk()));
        assertThat(closed).containsEntry("status", "CLOSED");
        assertThat(json(approve(finance2, y, approveKey).andExpect(status().isOk())))
                .isEqualTo(closed);
        assertThat(yearStatus(y)).isEqualTo("CLOSED");

        var entry = row(
                "SELECT id,reference,posting_date::text AS d FROM journal_entries WHERE tenant_id=? AND source='CLOSING'",
                t);
        assertThat(entry).containsEntry("d", y.end().toString()).containsEntry("reference", number);
        var posted = rows(
                "SELECT account,debit,credit FROM journal_lines WHERE tenant_id=? AND entry_id=? ORDER BY account",
                t,
                entry.get("id"));
        assertThat(posted).hasSize(4);
        assertThat(yearBalance("SALES_REVENUE", y.end())).isEqualByComparingTo("0");
        assertThat(yearBalance("SALES_RETURNS", y.end())).isEqualByComparingTo("0");
        assertThat(yearBalance("MAINTENANCE_EXPENSE", y.end())).isEqualByComparingTo("0");
        assertThat(yearBalance("RETAINED_EARNINGS", y.end())).isEqualByComparingTo("-10749.150001");

        // The profit and loss leaves the closing journal out; the balance sheet still balances.
        var pl = get(finance, "/api/accounting/statements/profit-and-loss?from=" + y.start() + "&to=" + y.end());
        assertThat(amount(map(map(pl, "totals"), "net_profit"), "amount")).isEqualByComparingTo("10749.150001");
        var bs = get(finance, "/api/accounting/statements/balance-sheet?asOf=" + y.end());
        assertThat(bs).containsEntry("balanced", true);
        assertThat(amount(map(map(bs, "totals"), "current_earnings"), "amount")).isEqualByComparingTo("0");

        // The closing entry is reversed only by reopening its year; the entry view names its year-end close as the
        // owning document (EP-1c).
        assertThat(get(finance, "/api/accounting/entries/" + entry.get("id")))
                .containsEntry("can_reverse", false)
                .containsEntry("owner", "year-end close " + number);
        var reverse = json(command(
                        finance,
                        "/api/accounting/entries/" + entry.get("id") + "/reverse",
                        new AccountingCommands.Reverse(null, "Trying to undo the year-end"))
                .andExpect(status().isConflict()));
        assertThat(str(reverse, "detail")).contains("is a year-end closing journal; reopen its fiscal year");

        // Audited, each with its outbox event.
        for (String action : List.of("FISCAL_YEAR_CLOSE_PREPARED", "FISCAL_YEAR_CLOSED")) {
            assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action=?", t, action))
                    .as(action)
                    .isOne();
            assertThat(count("SELECT COUNT(*) FROM outbox_events WHERE tenant_id=? AND event_type=?", t, action))
                    .as(action)
                    .isOne();
        }
        // EP-1b: the close names the fiscal year and records its status before and after.
        assertThat(row("""
                        SELECT entity_type,entity_id,actor_id,changes->'before'->>'status' AS before,
                               changes->'after'->>'status' AS after
                        FROM audit_events WHERE tenant_id=? AND action='FISCAL_YEAR_CLOSED'""", t))
                .containsEntry("entity_type", "FISCAL_YEAR")
                .containsEntry("entity_id", y.label())
                .containsEntry("before", "CLOSING")
                .containsEntry("after", "CLOSED")
                .extractingByKey("actor_id")
                .isNotNull();
    }

    @Test
    void checklistBlocksTheCloseUntilEveryPreconditionHolds() throws Exception {
        // The current year has not ended.
        var current = year(finance, current());
        assertThat(current).containsEntry("status", "OPEN").containsEntry("draft", true);
        assertThat(checkStatus(current, "YEAR_ENDED")).isEqualTo("BLOCKING");
        var notYet = json(prepare(finance, current(), id()).andExpect(status().isConflict()));
        assertThat(strings(notYet, "reasons")).anyMatch(r -> r.startsWith("The fiscal year has ended"));

        var y = previous();
        var p = y.previous();
        posted(y.start().plusDays(3), dr("BANK", "500"), cr("SALES_REVENUE", "500"));
        draft(finance, y.end(), dr("MAINTENANCE_EXPENSE", "75"), cr("BANK", "75"));
        supplierPayment(y.end().minusDays(1), "40");
        posted(p.end(), dr("BANK", "10"), cr("SALES_REVENUE", "10"));
        // A month closed directly in administration, not from the checklist, does not count.
        LocalDate first = y.start().withDayOfMonth(y.start().lengthOfMonth());
        command(admin, "/api/admin/periods/close", new AdminCommands.ClosePeriod(first.toString()))
                .andExpect(status().isOk());

        var checklist = year(finance, y);
        assertThat(exceptions(checklist))
                .containsExactlyInAnyOrder(
                        "EARLIER_YEARS:BLOCKING",
                        "MONTHS_CLOSED:BLOCKING",
                        "JOURNALS_PENDING:BLOCKING",
                        "PAYMENTS_PENDING:BLOCKING");
        assertOk(
                checklist, "YEAR_ENDED", "WRITE_OFFS_PENDING", "REFUNDS_PENDING", "TRIAL_BALANCE", "ACCOUNTS_POSTABLE");
        assertThat(number(check(checklist, "MONTHS_CLOSED"), "count")).isEqualTo(12);
        assertThat(map(check(checklist, "MONTHS_CLOSED"), "link"))
                .containsEntry("path", "/accounting?tab=period-close&period=" + first);
        assertThat(str(check(checklist, "EARLIER_YEARS"), "detail"))
                .isEqualTo("Close fiscal year " + p.label() + " first");
        assertThat(map(check(checklist, "JOURNALS_PENDING"), "link"))
                .containsEntry("path", "/accounting?tab=journals&status=open");
        assertThat(amount(check(checklist, "PAYMENTS_PENDING"), "amount")).isEqualByComparingTo("40");
        assertThat(map(checklist, "actions")).containsEntry("canPrepare", false);
        var refused = json(prepare(finance, y, id()).andExpect(status().isConflict()));
        assertThat(strings(refused, "reasons")).hasSize(4);
        assertThat(yearStatus(y)).isEqualTo("OPEN");
        assertThat(count("SELECT COUNT(*) FROM fiscal_year_closings WHERE tenant_id=?", t))
                .isZero();
    }

    @Test
    void startMonthDefinesTheYearsAndIsFixedOnceAYearIsClosed() throws Exception {
        var years = get(finance, BASE + "/years");
        assertThat(map(years, "settings"))
                .containsEntry("startMonth", 4)
                .containsEntry("startMonthName", "April")
                .containsEntry("changeable", true);
        assertThat(list(years, "items"))
                .extracting(i -> i.get("label"))
                .containsExactly(current().label());
        posted(previous().start(), dr("BANK", "1"), cr("SALES_REVENUE", "1"));
        assertThat(list(get(finance, BASE + "/years"), "items"))
                .extracting(i -> i.get("label"))
                .containsExactly(current().label(), previous().label());

        command(planner, BASE + "/settings", new YearEndCommands.Settings(1)).andExpect(status().isForbidden());
        command(finance, BASE + "/settings", new YearEndCommands.Settings(13)).andExpect(status().isBadRequest());
        var changed = json(command(finance, BASE + "/settings", new YearEndCommands.Settings(1))
                .andExpect(status().isOk()));
        assertThat(changed).containsEntry("changed", true).containsEntry("startMonthName", "January");
        var calendar = list(get(finance, BASE + "/years"), "items").getFirst();
        assertThat(calendar)
                .containsEntry("label", String.valueOf(today.getYear()))
                .containsEntry("start", today.getYear() + "-01-01")
                .containsEntry("end", today.getYear() + "-12-31");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='FISCAL_YEAR_START_CHANGED'",
                        t))
                .isOne();
        command(admin, BASE + "/settings", new YearEndCommands.Settings(4)).andExpect(status().isOk());

        closeYear(previous());
        var locked = json(command(finance, BASE + "/settings", new YearEndCommands.Settings(1))
                .andExpect(status().isConflict()));
        assertThat(str(locked, "detail"))
                .isEqualTo("The fiscal-year start month cannot change while fiscal year "
                        + previous().label() + " is closed or being closed");
        assertThat(map(get(finance, BASE + "/years"), "settings")).containsEntry("changeable", false);
        // The database holds the same rule.
        assertThat(catchUpdate("INSERT INTO fiscal_year_settings(tenant_id,start_month,updated_by) VALUES(?,1,?)"))
                .contains("cannot change while fiscal year " + previous().label());
    }

    @Test
    void reopenReversesTheClosingJournalAndClosingAgainPreparesANewOne() throws Exception {
        var y = previous();
        posted(y.start().plusDays(1), dr("BANK", "1000"), cr("SALES_REVENUE", "1000"));
        posted(y.end(), dr("MAINTENANCE_EXPENSE", "300"), cr("BANK", "300"));
        closeYear(y);

        // Locked: nothing dated in the year posts, none of its periods reopens.
        LocalDate late = y.end().minusDays(3);
        String journal = draft(finance, late, dr("MAINTENANCE_EXPENSE", "5"), cr("BANK", "5"));
        var refused = json(command(finance, "/api/accounting/journals/" + journal + "/submit", null)
                .andExpect(status().isConflict()));
        assertThat(str(refused, "detail"))
                .isEqualTo("The fiscal year " + y.label() + " is closed; no posting can be dated " + late);
        var period = json(
                command(admin, "/api/admin/periods/reopen", new AdminCommands.ReopenPeriod("Correct a late invoice"))
                        .andExpect(status().isConflict()));
        assertThat(str(period, "detail"))
                .contains("lies in the closed fiscal year " + y.label() + "; reopen the fiscal year first");

        // ADMIN only, with a reason, only a closed year.
        assertThat(map(year(finance, y), "actions")).containsEntry("canReopen", false);
        assertThat(map(year(admin, y), "actions")).containsEntry("canReopen", true);
        reopen(finance, y, "Auditor's adjustment", id()).andExpect(status().isForbidden());
        reopen(admin, y, "no", id()).andExpect(status().isBadRequest());
        reopen(admin, current(), "Nothing to reopen here", id()).andExpect(status().isConflict());
        String key = id();
        var reopened =
                json(reopen(admin, y, "Auditor's adjustment to stock", key).andExpect(status().isOk()));
        assertThat(reopened).containsEntry("status", "REOPENED");
        assertThat(json(reopen(admin, y, "Auditor's adjustment to stock", key).andExpect(status().isOk())))
                .isEqualTo(reopened);
        var closing = row("SELECT * FROM fiscal_year_closings WHERE tenant_id=?", t);
        assertThat(closing)
                .containsEntry("status", "REVERSED")
                .containsEntry("reversal_reason", "Auditor's adjustment to stock");
        var reversal = row(
                "SELECT source,reverses_entry_id,posting_date::text AS d FROM journal_entries WHERE tenant_id=? AND id=?",
                t,
                closing.get("reversal_entry_id"));
        assertThat(reversal)
                .containsEntry("source", "REVERSAL")
                .containsEntry("reverses_entry_id", closing.get("entry_id"))
                .containsEntry("d", y.end().toString());
        assertThat(yearBalance("SALES_REVENUE", y.end())).isEqualByComparingTo("-1000");
        assertThat(yearBalance("RETAINED_EARNINGS", y.end())).isEqualByComparingTo("0");
        assertThat(row("SELECT reopen_reason FROM fiscal_years WHERE tenant_id=?", t))
                .containsEntry("reopen_reason", "Auditor's adjustment to stock");
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='FISCAL_YEAR_REOPENED'", t))
                .isOne();
        // Its months stay closed: the period lock refuses the late journal now.
        var periodLock = json(command(finance, "/api/accounting/journals/" + journal + "/submit", null)
                .andExpect(status().isConflict()));
        assertThat(str(periodLock, "detail")).isEqualTo("The financial period covering " + late + " is closed");

        // The draft is still open, so the year cannot close again until it is cancelled.
        var pending = json(prepare(finance2, y, id()).andExpect(status().isConflict()));
        assertThat(strings(pending, "reasons")).anyMatch(r -> r.contains("journal"));
        command(
                        finance,
                        "/api/accounting/journals/" + journal + "/cancel",
                        new AccountingCommands.Reason("Posted in the next year instead"))
                .andExpect(status().isOk());

        // Closing again prepares a new closing journal.
        var again = json(prepare(finance2, y, id()).andExpect(status().isOk()));
        assertThat(again).containsEntry("number", "YE-" + y.label().replace('/', '-') + "-2");
        approve(finance, y, id()).andExpect(status().isOk());
        assertThat(yearStatus(y)).isEqualTo("CLOSED");
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND source='CLOSING'", t))
                .isEqualTo(2);
        assertThat(yearBalance("RETAINED_EARNINGS", y.end())).isEqualByComparingTo("-700");
        var pl = get(finance, "/api/accounting/statements/profit-and-loss?from=" + y.start() + "&to=" + y.end());
        assertThat(amount(map(map(pl, "totals"), "net_profit"), "amount")).isEqualByComparingTo("700");
        assertThat(list(year(admin, y), "history"))
                .extracting(h -> h.get("status"))
                .containsExactly("POSTED", "REVERSED");
    }

    @Test
    void onlyTheMostRecentClosedYearCanBeReopened() throws Exception {
        var y = previous();
        var p = y.previous();
        posted(p.start().plusDays(5), dr("BANK", "200"), cr("SALES_REVENUE", "200"));
        posted(y.start().plusDays(5), dr("BANK", "300"), cr("SALES_REVENUE", "300"));
        closeYear(p);
        closeMonths(y);
        prepare(finance, y, id()).andExpect(status().isOk());
        var closing =
                json(reopen(admin, p, "Restate the opening balances", id()).andExpect(status().isConflict()));
        assertThat(str(closing, "detail")).contains("Fiscal year " + y.label() + " is being closed");
        approve(finance2, y, id()).andExpect(status().isOk());
        var closed = json(reopen(admin, p, "Restate the opening balances", id()).andExpect(status().isConflict()));
        assertThat(str(closed, "detail"))
                .isEqualTo("Fiscal year " + y.label() + " is closed; only the most recent closed year can be reopened");
        assertThat(map(year(admin, p), "actions")).containsEntry("canReopen", false);
        assertThat(list(get(admin, BASE + "/years"), "items"))
                .filteredOn(i -> Boolean.TRUE.equals(i.get("latestClosed")))
                .extracting(i -> i.get("label"))
                .containsExactly(y.label());
        reopen(admin, y, "Late supplier credit note", id()).andExpect(status().isOk());
        reopen(admin, p, "Restate the opening balances", id()).andExpect(status().isOk());
        assertThat(yearStatus(p)).isEqualTo("REOPENED");
        assertThat(yearStatus(y)).isEqualTo("REOPENED");
    }

    @Test
    void cancelledOrOutdatedClosingJournalsArePreparedAgain() throws Exception {
        var y = previous();
        posted(y.start(), dr("BANK", "800"), cr("SALES_REVENUE", "800"));
        closeMonths(y);
        prepare(finance, y, id()).andExpect(status().isOk());
        cancel(finance2, y, "x", id()).andExpect(status().isBadRequest());
        cancel(finance2, y, "Retained earnings not reviewed yet", id()).andExpect(status().isOk());
        assertThat(yearStatus(y)).isEqualTo("OPEN");
        assertThat(row("SELECT status,cancel_reason FROM fiscal_year_closings WHERE tenant_id=?", t))
                .containsEntry("status", "CANCELLED")
                .containsEntry("cancel_reason", "Retained earnings not reviewed yet");
        var nothing = json(approve(finance2, y, id()).andExpect(status().isConflict()));
        assertThat(str(nothing, "detail")).contains("No closing journal of fiscal year " + y.label());

        prepare(finance, y, id()).andExpect(status().isOk());
        // The ledger changes while it awaits approval: the last month is reopened, a journal posts, the month closes
        // again from the checklist.
        command(admin, "/api/admin/periods/reopen", new AdminCommands.ReopenPeriod("Late supplier credit note"))
                .andExpect(status().isOk());
        posted(y.end(), dr("MAINTENANCE_EXPENSE", "50"), cr("BANK", "50"));
        close(finance, y.end(), id()).andExpect(status().isOk());
        var outdated = json(approve(finance2, y, id()).andExpect(status().isConflict()));
        assertThat(str(outdated, "detail")).contains("changed since closing journal");
        assertThat(yearStatus(y)).isEqualTo("CLOSING");

        cancel(finance2, y, "Ledger changed after preparation", id()).andExpect(status().isOk());
        var third = json(prepare(finance, y, id()).andExpect(status().isOk()));
        assertThat(third).containsEntry("number", "YE-" + y.label().replace('/', '-') + "-3");
        approve(finance2, y, id()).andExpect(status().isOk());
        var lines = list(preview(finance, y), "lines");
        assertThat(lines)
                .extracting(l -> l.get("account"))
                .containsExactly("SALES_REVENUE", "MAINTENANCE_EXPENSE", "RETAINED_EARNINGS");
        assertLine(lines.get(2), "0", "750");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='FISCAL_YEAR_CLOSE_CANCELLED'",
                        t))
                .isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void stateShowsOverdueYearsAndClosingJournalsAwaitingApproval() throws Exception {
        var old = previous().previous();
        posted(old.start().plusDays(1), dr("BANK", "50"), cr("SALES_REVENUE", "50"));
        var state = (Map<String, Object>) get(finance, "/api/state?days=14").get("year_end");
        var overdue = list(state, "overdue");
        assertThat(overdue).extracting(o -> o.get("label")).containsExactly(old.label());
        assertThat(number(overdue.getFirst(), "days")).isGreaterThan(YearEndQuery.OVERDUE_DAYS);
        assertThat(get(planner, "/api/state?days=14")).doesNotContainKey("year_end");

        closeMonths(old);
        prepare(finance, old, id()).andExpect(status().isOk());
        var mine = (Map<String, Object>) get(finance, "/api/state?days=14").get("year_end");
        assertThat(number(mine, "awaiting_approval")).isOne();
        assertThat(number(mine, "awaiting_my_approval")).isZero();
        var other = (Map<String, Object>) get(finance2, "/api/state?days=14").get("year_end");
        assertThat(number(other, "awaiting_my_approval")).isOne();
        assertThat(list(other, "awaiting").getFirst()).containsEntry("label", old.label());
        approve(finance2, old, id()).andExpect(status().isOk());
        var after = (Map<String, Object>) get(finance, "/api/state?days=14").get("year_end");
        assertThat(list(after, "overdue")).isEmpty();
        assertThat(number(after, "awaiting_approval")).isZero();
    }

    @Test
    void onlyFinanceAndAdministratorsUseYearEndAndEachWorkspaceHasItsOwnYears() throws Exception {
        var y = previous();
        for (Actor who : List.of(planner, viewer, salesRep, warehouse)) {
            query(who, BASE + "/years").andExpect(status().isForbidden());
            query(who, BASE + "/years/" + y.key()).andExpect(status().isForbidden());
            query(who, BASE + "/years/" + y.key() + "/preview").andExpect(status().isForbidden());
            query(who, BASE + "/years/" + y.key() + "/statements").andExpect(status().isForbidden());
            query(who, BASE + "/cash-flow-categories").andExpect(status().isForbidden());
            prepare(who, y, id()).andExpect(status().isForbidden());
            command(who, BASE + "/settings", new YearEndCommands.Settings(1)).andExpect(status().isForbidden());
        }
        query(finance, BASE + "/years/1800").andExpect(status().isBadRequest());
        query(finance, BASE + "/years/next").andExpect(status().isBadRequest());

        posted(y.start(), dr("BANK", "100"), cr("SALES_REVENUE", "100"));
        closeYear(y);
        var other = createTenant("Other ledger");
        var otherAdmin = createUser(other.id(), "ADMIN");
        var otherFinance = createUser(other.id(), "FINANCE");
        assertThat(year(otherFinance, y)).containsEntry("status", "OPEN");
        // The other workspace still posts into those dates; this one does not.
        s.journal(otherAdmin, "OTHER", "Other workspace", "CASH", "BANK", bd("5"), y.end());
        reopen(otherAdmin, y, "Not this workspace's year", id()).andExpect(status().isConflict());
        command(
                        otherFinance,
                        BASE + "/accounts/" + accountId(t, "BANK") + "/cash-flow",
                        new YearEndCommands.CashFlow("OPERATING"))
                .andExpect(status().isNotFound());
        assertThat(yearStatus(y)).isEqualTo("CLOSED");
    }

    // ------------------------------------------------------------------ helpers

    private static void assertLine(Map<String, Object> line, String debit, String credit) {
        assertThat(amount(line, "debit")).as(line.get("account") + " debit").isEqualByComparingTo(debit);
        assertThat(amount(line, "credit")).as(line.get("account") + " credit").isEqualByComparingTo(credit);
    }

    /** Balance of {@code code} over every entry dated up to {@code date}. */
    private BigDecimal yearBalance(String code, LocalDate date) {
        return decimal("""
                SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id
                WHERE l.tenant_id=? AND l.account=? AND e.posting_date<=?""", t, code, date);
    }

    private String catchUpdate(String sql) {
        try {
            update(sql, t, admin.id());
            return "";
        } catch (RuntimeException e) {
            return String.valueOf(e.getMessage());
        }
    }
}
