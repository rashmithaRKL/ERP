package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V28 financial statements over a ledger built from manual journals in January and February 2024: the profit and loss
 * (sections, roll-ups through header accounts, the cost-of-sales mapping, contra accounts with their sign, hidden zero
 * rows, comparisons), the balance sheet (current earnings, always balanced, comparison, contra assets), the cash book
 * (opening + movements = closing = ledger balance, paging, documents, cash-account rule), the audited CSV exports,
 * permissions and tenant isolation.
 */
class FinancialStatementsTest extends AccountingTestSupport {
    static final LocalDate JAN = LocalDate.of(2024, 1, 1);

    String equipment;

    @BeforeEach
    void ledger() throws Exception {
        account("OTHER_INCOME", "Other income", "INCOME", false, true, "INCOME");
        account("SCRAP_SALES", "Scrap sales", "INCOME", false, false, "OTHER_INCOME");
        account("COST_OF_SALES", "Cost of sales", "EXPENSE", false, true, "EXPENSES");
        account("FREIGHT_IN", "Freight inwards", "EXPENSE", false, false, "COST_OF_SALES");
        account("RENT_EXPENSE", "Rent", "EXPENSE", false, false, "EXPENSES");
        account("DEPRECIATION", "Depreciation", "EXPENSE", false, false, "EXPENSES");
        account("UNUSED_EXPENSE", "Never used", "EXPENSE", false, false, "EXPENSES");
        equipment = account("EQUIPMENT", "Equipment", "ASSET", false, false, "ASSETS");
        account("ACCUM_DEPRECIATION", "Accumulated depreciation", "ASSET", true, false, "ASSETS");

        posted(day(1, 5), dr("EQUIPMENT", "120000"), cr("OPENING_EQUITY", "120000"));
        posted(day(1, 10), dr("BANK", "50000"), cr("SALES_REVENUE", "50000"));
        posted(day(1, 12), dr("SALES_RETURNS", "2000"), cr("BANK", "2000"));
        posted(day(1, 15), dr("COST_OF_GOODS_SOLD", "20000"), cr("BANK", "20000"));
        posted(day(1, 18), dr("FREIGHT_IN", "1500"), cr("CASH", "1500"));
        posted(day(1, 20), dr("RENT_EXPENSE", "8000"), cr("BANK", "8000"));
        posted(day(1, 25), dr("BANK", "700"), cr("SCRAP_SALES", "700"));
        posted(day(1, 31), dr("DEPRECIATION", "1000"), cr("ACCUM_DEPRECIATION", "1000"));
        posted(day(2, 10), dr("BANK", "30000.55"), cr("SALES_REVENUE", "30000.55"));
        posted(day(2, 15), dr("COST_OF_GOODS_SOLD", "12000.10"), cr("BANK", "12000.10"));
        posted(day(2, 29), dr("DEPRECIATION", "1000"), cr("ACCUM_DEPRECIATION", "1000"));
    }

    static LocalDate day(int month, int day) {
        return LocalDate.of(2024, month, day);
    }

    String account(String code, String name, String type, boolean contra, boolean header, String parent)
            throws Exception {
        command(
                        finance,
                        "/api/accounting/accounts",
                        new AccountingCommands.Account(code, name, type, contra, header, accountId(t, parent), ""))
                .andExpect(status().isOk());
        return accountId(t, code);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> m, String key) {
        return (Map<String, Object>) m.get(key);
    }

    static Map<String, Object> section(Map<String, Object> statement, String key) {
        return list(statement, "sections").stream()
                .filter(s -> key.equals(s.get("key")))
                .findFirst()
                .orElseThrow();
    }

    static Map<String, Object> row(Map<String, Object> section, String code) {
        return list(section, "rows").stream()
                .filter(r -> code.equals(r.get("code")))
                .findFirst()
                .orElse(null);
    }

    static BigDecimal amount(Map<String, Object> m, String key) {
        return new BigDecimal(String.valueOf(m.get(key)));
    }

    static BigDecimal total(Map<String, Object> statement, String key, String field) {
        return amount(map(map(statement, "totals"), key), field);
    }

    @Test
    void profitAndLossRollsUpSectionsWithTheCostOfSalesMappingAndContraSigns() throws Exception {
        var pl = get(finance, "/api/accounting/statements/profit-and-loss?from=2024-01-01&to=2024-01-31");
        assertThat(pl.get("from")).isEqualTo("2024-01-01");
        assertThat(pl.get("comparison")).isNull();

        var revenue = section(pl, "revenue");
        assertThat(amount(row(revenue, "SALES_REVENUE"), "amount")).isEqualByComparingTo("50000");
        // The contra income account reduces revenue: shown with its sign.
        var returns = row(revenue, "SALES_RETURNS");
        assertThat(amount(returns, "amount")).isEqualByComparingTo("-2000");
        assertThat(returns.get("contra")).isEqualTo(true);
        // A header below the top-level INCOME header rolls up its sub-account; the top-level header is the section.
        var other = row(revenue, "OTHER_INCOME");
        assertThat(other).containsEntry("header", true).containsEntry("depth", 0);
        assertThat(amount(other, "amount")).isEqualByComparingTo("700");
        var scrap = row(revenue, "SCRAP_SALES");
        assertThat(scrap).containsEntry("depth", 1).containsEntry("parent_id", other.get("id"));
        assertThat(row(revenue, "INCOME")).isNull();
        assertThat(amount(revenue, "total")).isEqualByComparingTo("48700");

        // Cost of sales: the system code and everything below a COST_OF_SALES header.
        var cost = section(pl, "cost_of_sales");
        assertThat(list(cost, "rows"))
                .extracting(r -> r.get("code"))
                .containsExactly("COST_OF_GOODS_SOLD", "COST_OF_SALES", "FREIGHT_IN");
        assertThat(amount(cost, "total")).isEqualByComparingTo("21500");

        var operating = section(pl, "operating_expenses");
        assertThat(list(operating, "rows"))
                .extracting(r -> r.get("code"))
                .containsExactly("DEPRECIATION", "RENT_EXPENSE");
        assertThat(amount(operating, "total")).isEqualByComparingTo("9000");

        assertThat(total(pl, "revenue", "amount")).isEqualByComparingTo("48700");
        assertThat(total(pl, "cost_of_sales", "amount")).isEqualByComparingTo("21500");
        assertThat(total(pl, "gross_profit", "amount")).isEqualByComparingTo("27200");
        assertThat(total(pl, "operating_expenses", "amount")).isEqualByComparingTo("9000");
        assertThat(total(pl, "net_profit", "amount")).isEqualByComparingTo("18200");
        // Net profit is exactly what income and expense accounts moved by (credits minus debits).
        assertThat(total(pl, "net_profit", "amount")).isEqualByComparingTo(decimal("""
                        SELECT COALESCE(SUM(l.credit-l.debit),0) FROM journal_lines l
                        JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id
                        JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                        WHERE l.tenant_id=? AND g.type IN ('INCOME','EXPENSE') AND e.posting_date BETWEEN ? AND ?""", t, day(1, 1), day(1, 31)));

        // Zero rows are hidden unless asked for; exact decimals in February.
        assertThat(row(operating, "UNUSED_EXPENSE")).isNull();
        var withZero =
                get(finance, "/api/accounting/statements/profit-and-loss?from=2024-01-01&to=2024-01-31&zero=true");
        assertThat(amount(row(section(withZero, "operating_expenses"), "UNUSED_EXPENSE"), "amount"))
                .isZero();
        assertThat(total(withZero, "net_profit", "amount")).isEqualByComparingTo("18200");
        var february = get(finance, "/api/accounting/statements/profit-and-loss?from=2024-02-01&to=2024-02-29");
        assertThat(total(february, "gross_profit", "amount")).isEqualByComparingTo("18000.45");
        assertThat(total(february, "net_profit", "amount")).isEqualByComparingTo("17000.45");
        assertThat(row(section(february, "revenue"), "SALES_RETURNS")).isNull();
    }

    @Test
    void profitAndLossComparesWithThePreviousPeriodAYearEarlierOrAChosenRange() throws Exception {
        // Whole months move back by whole months: February against January.
        var previous = get(
                finance, "/api/accounting/statements/profit-and-loss?from=2024-02-01&to=2024-02-29&compare=previous");
        assertThat(map(previous, "comparison"))
                .containsEntry("mode", "previous")
                .containsEntry("from", "2024-01-01")
                .containsEntry("to", "2024-01-31");
        assertThat(total(previous, "net_profit", "amount")).isEqualByComparingTo("17000.45");
        assertThat(total(previous, "net_profit", "compare")).isEqualByComparingTo("18200");
        assertThat(total(previous, "net_profit", "difference")).isEqualByComparingTo("-1199.55");
        var returns = row(section(previous, "revenue"), "SALES_RETURNS");
        assertThat(amount(returns, "amount")).isZero(); // shown: the comparison column has an amount
        assertThat(amount(returns, "compare")).isEqualByComparingTo("-2000");
        assertThat(amount(returns, "difference")).isEqualByComparingTo("2000");
        assertThat(amount(section(previous, "revenue"), "total_compare")).isEqualByComparingTo("48700");

        // Other ranges move back by the same number of days.
        var days = get(
                finance, "/api/accounting/statements/profit-and-loss?from=2024-01-10&to=2024-01-20&compare=previous");
        assertThat(map(days, "comparison")).containsEntry("from", "2023-12-30").containsEntry("to", "2024-01-09");
        assertThat(total(days, "net_profit", "compare")).isZero();

        var year =
                get(finance, "/api/accounting/statements/profit-and-loss?from=2024-01-01&to=2024-02-29&compare=year");
        assertThat(map(year, "comparison")).containsEntry("from", "2023-01-01").containsEntry("to", "2023-02-28");

        var range = get(
                finance,
                "/api/accounting/statements/profit-and-loss?from=2024-02-01&to=2024-02-29&compare=range&compareFrom=2024-01-15&compareTo=2024-01-20");
        assertThat(total(range, "cost_of_sales", "compare")).isEqualByComparingTo("21500");
        assertThat(total(range, "operating_expenses", "compare")).isEqualByComparingTo("8000");

        query(finance, "/api/accounting/statements/profit-and-loss?from=2024-02-01&to=2024-01-01")
                .andExpect(status().isConflict());
        query(finance, "/api/accounting/statements/profit-and-loss?from=2024-02-30")
                .andExpect(status().isBadRequest());
        query(finance, "/api/accounting/statements/profit-and-loss?compare=quarter")
                .andExpect(status().isBadRequest());
        query(finance, "/api/accounting/statements/profit-and-loss?compare=range&compareFrom=2024-01-01")
                .andExpect(status().isBadRequest());
    }

    @Test
    void balanceSheetAlwaysBalancesWithCurrentEarnings() throws Exception {
        var jan = get(finance, "/api/accounting/statements/balance-sheet?asOf=2024-01-31");
        var assets = section(jan, "assets");
        assertThat(amount(row(assets, "BANK"), "amount")).isEqualByComparingTo("20700");
        assertThat(amount(row(assets, "CASH"), "amount")).isEqualByComparingTo("-1500");
        assertThat(amount(row(assets, "EQUIPMENT"), "amount")).isEqualByComparingTo("120000");
        // A contra asset (credit balance) reduces assets: shown with its sign.
        assertThat(amount(row(assets, "ACCUM_DEPRECIATION"), "amount")).isEqualByComparingTo("-1000");
        assertThat(amount(assets, "total")).isEqualByComparingTo("138200");
        var equity = section(jan, "equity");
        assertThat(amount(row(equity, "OPENING_EQUITY"), "amount")).isEqualByComparingTo("120000");
        var earnings = list(equity, "rows").getLast();
        assertThat(earnings).containsEntry("id", "current-earnings").containsEntry("synthetic", true);
        assertThat(amount(earnings, "amount")).isEqualByComparingTo("18200");
        assertThat(total(jan, "current_earnings", "amount")).isEqualByComparingTo("18200");
        assertThat(total(jan, "equity", "amount")).isEqualByComparingTo("138200");
        assertThat(total(jan, "liabilities_and_equity", "amount")).isEqualByComparingTo("138200");
        assertThat(total(jan, "difference", "amount")).isZero();
        assertThat(jan.get("balanced")).isEqualTo(true);
        assertThat(list(section(jan, "liabilities"), "rows")).isEmpty();

        // Moving part of the profit to retained earnings changes the split, never the balance.
        posted(day(3, 1), dr("SALES_REVENUE", "10000"), cr("RETAINED_EARNINGS", "10000"));
        for (var asOf = day(1, 1); !asOf.isAfter(day(3, 5)); asOf = asOf.plusDays(4)) {
            var bs = get(finance, "/api/accounting/statements/balance-sheet?asOf=" + asOf);
            assertThat(bs.get("balanced")).as("balance sheet as of " + asOf).isEqualTo(true);
            assertThat(total(bs, "assets", "amount"))
                    .as("assets as of " + asOf)
                    .isEqualByComparingTo(total(bs, "liabilities_and_equity", "amount"));
        }
        var march = get(finance, "/api/accounting/statements/balance-sheet?asOf=2024-03-05&compareAsOf=2024-01-31");
        assertThat(total(march, "current_earnings", "amount")).isEqualByComparingTo("25200.45");
        assertThat(amount(row(section(march, "equity"), "RETAINED_EARNINGS"), "amount"))
                .isEqualByComparingTo("10000");
        assertThat(total(march, "assets", "amount")).isEqualByComparingTo("155200.45");
        assertThat(total(march, "assets", "compare")).isEqualByComparingTo("138200");
        assertThat(total(march, "assets", "difference")).isEqualByComparingTo("17000.45");
        assertThat(total(march, "difference", "compare")).isZero();
        assertThat(march.get("balanced")).isEqualTo(true);
        assertThat(amount(row(section(march, "assets"), "ACCUM_DEPRECIATION"), "compare"))
                .isEqualByComparingTo("-1000");

        var empty = get(finance, "/api/accounting/statements/balance-sheet?asOf=2023-12-31");
        assertThat(list(section(empty, "assets"), "rows")).isEmpty();
        assertThat(empty.get("balanced")).isEqualTo(true);
    }

    @Test
    void cashBookOpeningPlusMovementsEqualsClosingAndTheLedgerBalance() throws Exception {
        var accounts = get(finance, "/api/accounting/statements/cash-accounts");
        assertThat(list(accounts, "items")).extracting(r -> r.get("code")).containsExactly("BANK", "CASH");
        String bank = accountId(t, "BANK");
        assertThat(accounts.get("defaultId")).isEqualTo(bank);

        String path = "/api/accounting/statements/cash-book?account=" + bank + "&from=2024-01-15&to=2024-01-31";
        var book = get(finance, path);
        assertThat(amount(book, "opening")).isEqualByComparingTo("48000");
        var items = list(book, "items");
        assertThat(items)
                .extracting(r -> r.get("posting_date"))
                .containsExactly("2024-01-15", "2024-01-20", "2024-01-25");
        assertThat(items)
                .extracting(r -> amount(r, "balance").stripTrailingZeros().toPlainString())
                .containsExactly("28000", "20000", "20700");
        var first = items.getFirst();
        assertThat(first)
                .containsEntry("document_type", "MANUAL_JOURNAL")
                .containsEntry("counter_accounts", "COST_OF_GOODS_SOLD");
        assertThat(String.valueOf(first.get("document"))).startsWith("JV-");
        assertThat(amount(first, "payment")).isEqualByComparingTo("20000");
        assertThat(amount(items.get(2), "receipt")).isEqualByComparingTo("700");
        assertThat(amount(book, "receipts")).isEqualByComparingTo("700");
        assertThat(amount(book, "payments")).isEqualByComparingTo("28000");
        BigDecimal closing = amount(book, "closing");
        assertThat(closing)
                .isEqualByComparingTo(
                        amount(book, "opening").add(amount(book, "receipts")).subtract(amount(book, "payments")));
        // The closing balance is the ledger balance of BANK at the end date.
        assertThat(closing).isEqualByComparingTo(decimal("""
                        SELECT SUM(l.debit-l.credit) FROM journal_lines l
                        JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id
                        WHERE l.tenant_id=? AND l.account='BANK' AND e.posting_date<=?""", t, day(1, 31)));
        var bs = get(finance, "/api/accounting/statements/balance-sheet?asOf=2024-01-31");
        assertThat(closing).isEqualByComparingTo(amount(row(section(bs, "assets"), "BANK"), "amount"));

        // Keyset paging carries the running balance across pages; the closing balance is the range's.
        var page1 = get(finance, path + "&limit=2");
        assertThat(list(page1, "items")).hasSize(2);
        var page2 = get(finance, path + "&limit=2&before=" + page1.get("next"));
        assertThat(list(page2, "items")).hasSize(1);
        assertThat(amount(list(page2, "items").getFirst(), "balance")).isEqualByComparingTo("20700");
        assertThat(page2.get("next")).isEqualTo("");
        assertThat(amount(page2, "closing")).isEqualByComparingTo(closing);

        // Only bank and cash accounts (and accounts grouped with them) have a cash book.
        query(finance, "/api/accounting/statements/cash-book?account=" + equipment)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Choose a bank or cash account for the cash book"));
        account("CASH_AND_BANK", "Cash and bank", "ASSET", false, true, "ASSETS");
        account("PETTY_CASH", "Petty cash", "ASSET", false, false, "CASH_AND_BANK");
        assertThat(list(get(finance, "/api/accounting/statements/cash-accounts"), "items"))
                .extracting(r -> r.get("code"))
                .containsExactly("BANK", "CASH");
        var cash = account("CASH");
        command(
                        finance,
                        "/api/accounting/accounts/" + cash.get("id"),
                        new AccountingCommands.Account(
                                "CASH", "Cash on hand", "ASSET", false, false, accountId(t, "CASH_AND_BANK"), ""))
                .andExpect(status().isOk());
        assertThat(list(get(finance, "/api/accounting/statements/cash-accounts"), "items"))
                .extracting(r -> r.get("code"))
                .containsExactly("BANK", "CASH", "PETTY_CASH");
        // Defaults: BANK from the first of the end date's month.
        var defaults = get(finance, "/api/accounting/statements/cash-book?to=2024-02-29");
        assertThat(map(defaults, "account")).containsEntry("code", "BANK");
        assertThat(defaults.get("from")).isEqualTo("2024-02-01");
        assertThat(amount(defaults, "opening")).isEqualByComparingTo("20700");
        assertThat(amount(defaults, "closing")).isEqualByComparingTo("38700.45");
    }

    @Test
    void csvExportsAreAuditedAndStatementsAreForFinanceOnlyAndTenantScoped() throws Exception {
        String bank = accountId(t, "BANK");
        var pl = query(
                        finance,
                        "/api/accounting/statements/profit-and-loss/export?from=2024-02-01&to=2024-02-29&compare=previous")
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andReturn()
                .getResponse();
        assertThat(pl.getHeader("Content-Disposition")).contains("profit-and-loss-2024-02-01-to-2024-02-29.csv");
        String plCsv = pl.getContentAsString();
        assertThat(plCsv)
                .contains("\"Revenue\",\"SALES_REVENUE\",\"Sales revenue\",1,30000.55,50000.00,-19999.45")
                .contains(",,\"Net profit\",,17000.45,18200.00,-1199.55");
        String bsCsv = query(finance, "/api/accounting/statements/balance-sheet/export?asOf=2024-01-31")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(bsCsv)
                .contains("\"Equity\",\"\",\"Current earnings\",1,18200.00")
                .contains("\"Assets\",\"ACCUM_DEPRECIATION\",\"Accumulated depreciation\",1,-1000.00")
                .contains(",,\"Total liabilities and equity\",,138200.00");
        String cbCsv = query(
                        finance,
                        "/api/accounting/statements/cash-book/export?account=" + bank
                                + "&from=2024-01-15&to=2024-01-31")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(cbCsv)
                .contains("\"Opening balance\",,,,,48000.00")
                .contains("\"Closing balance\",,,700.00,28000.00,20700.00");
        assertThat(rows(
                        "SELECT reference,detail FROM audit_events WHERE tenant_id=? AND action='FINANCIAL_STATEMENT_EXPORTED' ORDER BY created_at",
                        t))
                .extracting(r -> r.get("reference") + ": " + r.get("detail"))
                .containsExactly(
                        "Profit and loss: From 2024-02-01 to 2024-02-29, compared with 2024-01-01 to 2024-01-31",
                        "Balance sheet: As of 2024-01-31",
                        "Cash book BANK: From 2024-01-15 to 2024-01-31");

        for (var who : List.of(planner, viewer, createUser(t, "SALES"), createUser(t, "WAREHOUSE"))) {
            query(who, "/api/accounting/statements/profit-and-loss").andExpect(status().isForbidden());
            query(who, "/api/accounting/statements/balance-sheet").andExpect(status().isForbidden());
            query(who, "/api/accounting/statements/cash-accounts").andExpect(status().isForbidden());
            query(who, "/api/accounting/statements/cash-book").andExpect(status().isForbidden());
            query(who, "/api/accounting/statements/balance-sheet/export").andExpect(status().isForbidden());
        }
        get(admin, "/api/accounting/statements/balance-sheet?asOf=2024-01-31");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='FINANCIAL_STATEMENT_EXPORTED'",
                        t))
                .isEqualTo(3);

        // Another tenant sees its own (empty) ledger and cannot open this tenant's accounts.
        var other = createTenant("Other ledger");
        var otherFinance = createUser(other.id(), "FINANCE");
        var theirs = get(otherFinance, "/api/accounting/statements/profit-and-loss?from=2024-01-01&to=2024-12-31");
        assertThat(total(theirs, "net_profit", "amount")).isZero();
        assertThat(get(otherFinance, "/api/accounting/statements/balance-sheet?asOf=2024-12-31")
                        .get("balanced"))
                .isEqualTo(true);
        query(otherFinance, "/api/accounting/statements/cash-book?account=" + bank)
                .andExpect(status().isNotFound());
    }
}
