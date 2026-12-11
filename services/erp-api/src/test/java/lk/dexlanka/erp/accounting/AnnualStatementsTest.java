package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V79 annual statements: profit or loss without the closing journal, financial position, changes in equity and cash
 * flows (indirect method) for a year beside the previous one, their reconciliations, the draft label of a year that is
 * not closed, cash-flow categories and the audited CSV export.
 */
class AnnualStatementsTest extends YearEndTestSupport {

    @Test
    @SuppressWarnings("unchecked")
    void statementsOfAnOpenYearReconcileWithTheClosedYearAsComparative() throws Exception {
        var p = previous();
        var y = current();
        account("STATED_CAPITAL", "Stated capital", "EQUITY", false, "EQUITY");
        account("EQUIPMENT", "Equipment", "ASSET", false, "ASSETS");
        account("ACC_DEP", "Accumulated depreciation", "ASSET", true, "ASSETS");
        account("DEPRECIATION", "Depreciation", "EXPENSE", false, "EXPENSES");
        account("UTILITIES", "Utilities", "EXPENSE", false, "EXPENSES");
        account("ACCRUED", "Accrued expenses", "LIABILITY", false, "LIABILITIES");
        account("TERM_LOAN", "Term loan", "LIABILITY", false, "LIABILITIES");
        account("PREPAID", "Prepaid expenses", "ASSET", false, "ASSETS");
        category("EQUIPMENT", "INVESTING");
        category("TERM_LOAN", "FINANCING");

        posted(p.start(), dr("BANK", "10000"), cr("STATED_CAPITAL", "10000"));
        posted(p.start().plusDays(5), dr("EQUIPMENT", "3000"), cr("BANK", "3000"));
        posted(p.start().plusDays(10), dr("BANK", "2000"), cr("TERM_LOAN", "2000"));
        posted(p.start().plusDays(30), dr("BANK", "5000.55"), cr("SALES_REVENUE", "5000.55"));
        posted(p.start().plusDays(40), dr("PREPAID", "100"), cr("BANK", "100"));
        posted(p.end(), dr("DEPRECIATION", "300"), cr("ACC_DEP", "300"));
        posted(p.end(), dr("UTILITIES", "400.20"), cr("ACCRUED", "400.20"));
        closeYear(p);
        posted(y.start(), dr("BANK", "1000"), cr("SALES_REVENUE", "1000"));
        posted(y.start(), dr("ACCRUED", "400.20"), cr("BANK", "400.20"));
        // A dividend paid straight from retained earnings: another movement in equity, a financing cash flow.
        posted(y.start(), dr("RETAINED_EARNINGS", "500"), cr("BANK", "500"));

        var st = statements(finance, y);
        assertThat(st)
                .containsEntry("draft", true)
                .containsEntry("draftLabel", "Draft — year not closed")
                .containsEntry("previousDraft", false)
                .containsEntry("basis", "Prepared for review — not certified")
                .containsEntry("balanced", true);
        assertThat(map(st, "year")).containsEntry("label", y.label()).containsEntry("status", "OPEN");
        assertThat(map(st, "previous")).containsEntry("label", p.label()).containsEntry("status", "CLOSED");
        assertThat(list(st, "reconciliations")).allSatisfy(r -> assertThat(r).containsEntry("status", "OK"));
        assertThat(list(st, "warnings")).isEmpty();

        var statements = list(st, "statements");
        // Profit or loss: the closed year's closing journal is left out of its comparative.
        var pl = statements.get(0);
        assertFigure(pl, "Profit for the year", "1000", "4300.35");
        // Financial position at both year ends.
        var position = statements.get(1);
        assertFigure(position, "Total non-current assets", "2700", "2700");
        assertFigure(position, "Total current assets", "14100.35", "14000.55");
        assertFigure(position, "Total assets", "16800.35", "16700.55");
        assertFigure(position, "Retained earnings", "3800.35", "4300.35");
        assertFigure(position, "Profit not yet closed to retained earnings", "1000", "0");
        assertFigure(position, "Total equity", "14800.35", "14300.35");
        assertFigure(position, "Total non-current liabilities", "2000", "2000");
        assertFigure(position, "Total current liabilities", "0", "400.20");
        assertFigure(position, "Total equity and liabilities", "16800.35", "16700.55");
        // Cash flows, indirect method.
        var cash = statements.get(2);
        assertFigure(cash, "Profit for the year", "1000", "4300.35");
        assertFigure(cash, "Accumulated depreciation", "0", "300");
        assertFigure(cash, "(Increase)/decrease in receivables and other current assets", "0", "-100");
        assertFigure(cash, "Increase/(decrease) in payables and other current liabilities", "-400.20", "400.20");
        assertFigure(cash, "Net cash from operating activities", "599.80", "4900.55");
        assertFigure(cash, "Equipment", "0", "-3000");
        assertFigure(cash, "Net cash from investing activities", "0", "-3000");
        assertFigure(cash, "Stated capital", "0", "10000");
        assertFigure(cash, "Term loan", "0", "2000");
        assertFigure(cash, "Retained earnings", "-500", "0");
        assertFigure(cash, "Net cash from financing activities", "-500", "12000");
        assertFigure(cash, "Net increase/(decrease) in cash and cash equivalents", "99.80", "13900.55");
        assertFigure(cash, "Cash and cash equivalents at the beginning of the year", "13900.55", "0");
        assertFigure(cash, "Cash and cash equivalents at the end of the year", "14000.35", "13900.55");

        // Changes in equity, both years.
        var equity = map(st, "changesInEquity");
        assertThat(list(equity, "columns"))
                .extracting(c -> c.get("key"))
                .containsExactly("STATED_CAPITAL", "RETAINED_EARNINGS");
        var years = list(equity, "years");
        assertThat(years).extracting(b -> b.get("label")).containsExactly(p.label(), y.label());
        assertEquityRow(years.get(0), "opening", "0", "0", "0");
        assertEquityRow(years.get(0), "profit", "0", "4300.35", "4300.35");
        assertEquityRow(years.get(0), "other", "10000", "0", "10000");
        assertEquityRow(years.get(0), "closing", "10000", "4300.35", "14300.35");
        assertEquityRow(years.get(1), "opening", "10000", "4300.35", "14300.35");
        assertEquityRow(years.get(1), "profit", "0", "1000", "1000");
        assertEquityRow(years.get(1), "other", "0", "-500", "-500");
        assertEquityRow(years.get(1), "closing", "10000", "4800.35", "14800.35");

        // The closed year itself: no draft label, its profit without the closing journal.
        var closed = statements(admin, p);
        assertThat(closed).containsEntry("draft", false).containsEntry("draftLabel", null);
        assertFigure(list(closed, "statements").get(0), "Profit for the year", "4300.35", "0");
        assertThat(closed).containsEntry("balanced", true);

        // A category that moves an account into cash: the cash flow no longer ties to the cash book, with a warning.
        category("PREPAID", "CASH");
        var warned = statements(finance, y);
        assertThat(warned).containsEntry("balanced", false);
        var book = list(warned, "reconciliations").stream()
                .filter(r -> "CASH_BOOK".equals(r.get("code")))
                .findFirst()
                .orElseThrow();
        assertThat(book).containsEntry("status", "WARNING");
        assertThat(amount(book, "amount")).isEqualByComparingTo("0");
        assertThat(amount(book, "compare")).isEqualByComparingTo("100");
        assertThat((List<String>) warned.get("warnings"))
                .singleElement()
                .asString()
                .contains("cash book");
        category("PREPAID", "AUTO");
        assertThat(statements(finance, y)).containsEntry("balanced", true);
    }

    @Test
    void cashFlowCategoriesHaveSensibleDefaultsAndAreSetByFinance() throws Exception {
        account("TERM_LOAN", "Term loan", "LIABILITY", false, "LIABILITIES");
        account("ACC_DEP", "Accumulated depreciation", "ASSET", true, "ASSETS");
        var items = list(get(finance, BASE + "/cash-flow-categories"), "items");
        assertThat(effective(items, "BANK")).isEqualTo("CASH");
        assertThat(effective(items, "CASH")).isEqualTo("CASH");
        assertThat(effective(items, "ACC_DEP")).isEqualTo("NON_CASH");
        assertThat(effective(items, "ACCOUNTS_RECEIVABLE")).isEqualTo("OPERATING");
        assertThat(effective(items, "RAW_INVENTORY")).isEqualTo("OPERATING");
        assertThat(effective(items, "ACCOUNTS_PAYABLE")).isEqualTo("OPERATING");
        assertThat(effective(items, "TERM_LOAN")).isEqualTo("OPERATING");
        assertThat(effective(items, "RETAINED_EARNINGS")).isEqualTo("FINANCING");
        assertThat(items).noneMatch(i -> "SALES_REVENUE".equals(i.get("code")));

        String loan = accountId(t, "TERM_LOAN");
        command(planner, BASE + "/accounts/" + loan + "/cash-flow", new YearEndCommands.CashFlow("FINANCING"))
                .andExpect(status().isForbidden());
        command(finance, BASE + "/accounts/" + loan + "/cash-flow", new YearEndCommands.CashFlow("BOGUS"))
                .andExpect(status().isBadRequest());
        var income = json(command(
                        finance,
                        BASE + "/accounts/" + accountId(t, "SALES_REVENUE") + "/cash-flow",
                        new YearEndCommands.CashFlow("OPERATING"))
                .andExpect(status().isConflict()));
        assertThat(str(income, "detail")).contains("Income and expense accounts have no cash-flow category");
        command(finance, BASE + "/accounts/" + loan + "/cash-flow", new YearEndCommands.CashFlow("FINANCING"))
                .andExpect(status().isOk());
        var set = list(get(finance, BASE + "/cash-flow-categories"), "items");
        assertThat(set.stream()
                        .filter(i -> "TERM_LOAN".equals(i.get("code")))
                        .findFirst()
                        .orElseThrow())
                .containsEntry("category", "FINANCING")
                .containsEntry("effective", "FINANCING")
                .containsEntry("automatic", false);
        // A category on a header applies to the accounts below it.
        command(
                        admin,
                        BASE + "/accounts/" + accountId(t, "INVENTORIES") + "/cash-flow",
                        new YearEndCommands.CashFlow("INVESTING"))
                .andExpect(status().isOk());
        assertThat(effective(list(get(finance, BASE + "/cash-flow-categories"), "items"), "RAW_INVENTORY"))
                .isEqualTo("INVESTING");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ACCOUNT_CASH_FLOW_CATEGORY_SET'",
                        t))
                .isEqualTo(2);
    }

    @Test
    void csvExportIsAuditedAndCarriesTheDraftLabel() throws Exception {
        var y = current();
        posted(y.start(), dr("BANK", "250"), cr("SALES_REVENUE", "250"));
        String path = BASE + "/years/" + y.key() + "/statements/export";
        query(planner, path).andExpect(status().isForbidden());
        var response =
                query(finance, path).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getContentType()).startsWith("text/csv");
        assertThat(response.getHeader("Content-Disposition"))
                .contains("annual-statements-" + y.label().replace('/', '-') + ".csv");
        String csv = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv)
                .startsWith("﻿")
                .contains("Draft — year not closed")
                .contains("Prepared for review — not certified")
                .contains("\"Statement of profit or loss\"")
                .contains("\"Statement of financial position\"")
                .contains("\"Statement of cash flows\"")
                .contains("\"Statement of changes in equity\"")
                .contains("250.00");
        assertThat(row(
                        "SELECT reference,detail FROM audit_events WHERE tenant_id=? AND action='FINANCIAL_STATEMENT_EXPORTED'",
                        t))
                .containsEntry("reference", "Annual statements " + y.label());
    }

    // ------------------------------------------------------------------ helpers

    private void account(String code, String name, String type, boolean contra, String parent) throws Exception {
        command(
                        finance,
                        "/api/accounting/accounts",
                        new AccountingCommands.Account(code, name, type, contra, false, accountId(t, parent), ""))
                .andExpect(status().isOk());
    }

    private void category(String code, String category) throws Exception {
        command(
                        finance,
                        BASE + "/accounts/" + accountId(t, code) + "/cash-flow",
                        new YearEndCommands.CashFlow(category))
                .andExpect(status().isOk());
    }

    private static String effective(List<Map<String, Object>> items, String code) {
        return str(
                items.stream()
                        .filter(i -> code.equals(i.get("code")))
                        .findFirst()
                        .orElseThrow(),
                "effective");
    }

    /** The first line labelled {@code label} has these amounts (year, comparative). */
    private static void assertFigure(Map<String, Object> statement, String label, String amount, String compare) {
        var line = list(statement, "lines").stream()
                .filter(l -> label.equals(l.get("label")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No line " + label + " in " + statement.get("title")));
        assertThat(amount(line, "amount")).as(label).isEqualByComparingTo(amount);
        assertThat(amount(line, "compare")).as(label + " (comparative)").isEqualByComparingTo(compare);
    }

    @SuppressWarnings("unchecked")
    private static void assertEquityRow(
            Map<String, Object> block, String key, String capital, String retained, String total) {
        var row = list(block, "rows").stream()
                .filter(r -> key.equals(r.get("key")))
                .findFirst()
                .orElseThrow();
        var values = (List<Object>) row.get("values");
        assertThat(new java.math.BigDecimal(String.valueOf(values.get(0))))
                .as(block.get("label") + " " + key + " capital")
                .isEqualByComparingTo(capital);
        assertThat(new java.math.BigDecimal(String.valueOf(values.get(1))))
                .as(block.get("label") + " " + key + " retained")
                .isEqualByComparingTo(retained);
        assertThat(amount(row, "total"))
                .as(block.get("label") + " " + key + " total")
                .isEqualByComparingTo(total);
    }
}
