package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.accounting.PeriodCloseDemoSeed;
import lk.dexlanka.erp.accounting.PeriodCloseQuery;
import lk.dexlanka.erp.accounting.StatementsQuery;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.catalog.PartnerService;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.payables.PayablesDemoSeed;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.receivables.ReceivablesDemoSeed;
import lk.dexlanka.erp.sales.ReturnsService;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.tax.TaxAdminService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V28 statements and checklist over the demo data: the base, sales, item master, tax, general-ledger, receivables
 * and payables demo seeds, then the period-close seed. The balance sheet balances at several dates (current earnings
 * included), the receivables, payables and inventory reconciliations hold on the demo's real documents, last month's
 * checklist shows the seeded sign-offs and at least one warning, nothing is closed, and the seed is idempotent. The
 * demo tenant is removed afterwards.
 */
class PeriodCloseDemoSeedTest extends IntegrationTestBase {
    @Autowired
    ManufacturingService mo;

    @Autowired
    ProcurementService procurement;

    @Autowired
    QualityService quality;

    @Autowired
    SalesService sales;

    @Autowired
    ReturnsService returns;

    @Autowired
    CatalogService catalog;

    @Autowired
    PartnerService partners;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    ItemMasterDemoSeed itemMaster;

    @Autowired
    AccountingDemoSeed accounting;

    @Autowired
    ReceivablesDemoSeed receivables;

    @Autowired
    PayablesDemoSeed payables;

    @Autowired
    PeriodCloseDemoSeed periodClose;

    @Autowired
    StatementsQuery statements;

    @Autowired
    PeriodCloseQuery checklists;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            update("SET LOCAL session_replication_role = replica");
            for (var table : rows(
                    "SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name WHERE c.table_schema=current_schema() AND c.column_name='tenant_id' AND t.table_type='BASE TABLE'")) {
                update("DELETE FROM " + table.get("table_name") + " WHERE tenant_id=?", DemoPersonas.TENANT);
            }
            update("DELETE FROM tenants WHERE id=?", DemoPersonas.TENANT);
        });
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> m, String key) {
        return (Map<String, Object>) m.get(key);
    }

    static Map<String, Object> check(Map<String, Object> checklist, String code) {
        return list(checklist, "checks").stream()
                .filter(c -> code.equals(c.get("code")))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void statementsBalanceAndReconcileOverTheDemoDataAndTheChecklistIsSeeded() {
        String demo = DemoPersonas.TENANT;
        var finance = DemoPersonas.FINANCE;
        var tx = new TransactionTemplate(transactions);
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new SalesDemoSeed(s, sales, returns, mo, quality, catalog, partners, transactions, true).run(null);
        tx.executeWithoutResult(status -> itemMaster.seed());
        tx.executeWithoutResult(status -> accounting.persona());
        tx.executeWithoutResult(status -> accounting.seed());
        new lk.dexlanka.erp.tax.TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        tx.executeWithoutResult(status -> receivables.seed());
        tx.executeWithoutResult(status -> payables.seed());
        tx.executeWithoutResult(status -> periodClose.seed());

        LocalDate today = Store.today();
        LocalDate lastMonth = today.withDayOfMonth(1).minusDays(1);

        // The seed: fixed-asset accounts, the plant opening balance and last month's depreciation posted, the water
        // accrual still a draft, three tasks ticked by the accountant, nothing closed.
        assertThat(rows(
                        "SELECT status FROM manual_journals WHERE tenant_id=? AND posting_date>=? AND posting_date<=? ORDER BY status",
                        demo,
                        lastMonth.withDayOfMonth(1),
                        lastMonth))
                .extracting(r -> r.get("status"))
                .containsExactly("DRAFT", "POSTED", "POSTED");
        assertThat(rows(
                        "SELECT o.done_by,t.position FROM period_close_signoffs o JOIN period_close_tasks t ON t.tenant_id=o.tenant_id AND t.id=o.task_id WHERE o.tenant_id=? AND o.period_end=? AND o.done ORDER BY t.position",
                        demo,
                        lastMonth))
                .extracting(r -> r.get("done_by") + "@" + r.get("position"))
                .containsExactly("demo-finance@10", "demo-finance@40", "demo-finance@60");
        assertThat(count("SELECT COUNT(*) FROM financial_periods WHERE tenant_id=?", demo))
                .isZero();
        // The other seeds ran: the reconciliations below are checked on real receivables and payables documents.
        assertThat(count("SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=? AND posted_at IS NOT NULL", demo))
                .isGreaterThanOrEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=?", demo))
                .isGreaterThanOrEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=? AND status='POSTED'", demo))
                .isGreaterThanOrEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM supplier_invoices WHERE tenant_id=?", demo))
                .isGreaterThanOrEqualTo(3);

        // The balance sheet balances at every date, with current earnings, and beside a comparison date.
        for (var asOf : List.of(today, lastMonth, today.minusDays(20), today.minusDays(45), today.minusDays(90))) {
            var bs = statements.balanceSheet(finance, asOf.toString(), lastMonth.toString(), false);
            assertThat(bs.get("balanced")).as("balance sheet as of " + asOf).isEqualTo(true);
            var totals = map(bs, "totals");
            assertThat(new BigDecimal(String.valueOf(map(totals, "difference").get("amount"))))
                    .isZero();
            assertThat(new BigDecimal(String.valueOf(map(totals, "assets").get("amount"))))
                    .isEqualByComparingTo(new BigDecimal(
                            String.valueOf(map(totals, "liabilities_and_equity").get("amount"))));
        }
        var bs = statements.balanceSheet(finance, lastMonth.toString(), null, false);
        var assets = list(bs, "sections").getFirst();
        assertThat(list(assets, "rows"))
                .filteredOn(r -> "ACCUMULATED_DEPRECIATION".equals(r.get("code")))
                .singleElement()
                .satisfies(r -> assertThat((BigDecimal) r.get("amount")).isEqualByComparingTo("-40000"));
        var pl = statements.profitAndLoss(
                finance, lastMonth.withDayOfMonth(1).toString(), lastMonth.toString(), "previous", null, null, false);
        assertThat(list(list(pl, "sections").get(2), "rows"))
                .filteredOn(r -> "DEPRECIATION_EXPENSE".equals(r.get("code")))
                .singleElement()
                .satisfies(r -> assertThat((BigDecimal) r.get("amount")).isEqualByComparingTo("40000"));
        BigDecimal movement = decimal("""
                SELECT COALESCE(SUM(l.credit-l.debit),0) FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id
                JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                WHERE l.tenant_id=? AND g.type IN ('INCOME','EXPENSE') AND e.posting_date BETWEEN ? AND ?""", demo, lastMonth.withDayOfMonth(1), lastMonth);
        assertThat((BigDecimal) map(map(pl, "totals"), "net_profit").get("amount"))
                .isEqualByComparingTo(movement);

        // The subledgers reconcile with the ledger on the demo's real documents, today and at earlier period ends.
        for (var end : List.of(today, lastMonth, today.minusDays(20), today.minusDays(60))) {
            var cl = checklists.checklist(finance, end.toString());
            for (var code :
                    List.of("TRIAL_BALANCE", "AR_RECONCILIATION", "AP_RECONCILIATION", "INVENTORY_RECONCILIATION"))
                assertThat(check(cl, code).get("status"))
                        .as(code + " at " + end + ": " + check(cl, code).get("detail"))
                        .isEqualTo("OK");
        }

        // Last month's checklist: the seeded sign-offs, the draft accrual as a warning, and not closable yet.
        var cl = checklists.checklist(finance, lastMonth.toString());
        var drafts = check(cl, "JOURNAL_DRAFTS");
        assertThat(drafts.get("status")).isEqualTo("WARNING");
        assertThat(((Number) drafts.get("count")).longValue()).isGreaterThanOrEqualTo(1);
        assertThat(list(cl, "checks"))
                .anySatisfy(c -> assertThat(c.get("status")).isEqualTo("WARNING"));
        assertThat(list(cl, "tasks"))
                .filteredOn(t -> Boolean.TRUE.equals(t.get("done")))
                .extracting(t -> t.get("doneBy"))
                .containsOnly("Sanduni Rajapaksa")
                .hasSize(3);
        assertThat(cl.get("canClose")).isEqualTo(false);
        assertThat(map(cl, "period")).containsEntry("status", "OPEN");

        // Idempotent.
        long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", demo);
        tx.executeWithoutResult(status -> periodClose.seed());
        assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", demo))
                .isEqualTo(keys);
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", demo))
                .isZero();
    }
}
