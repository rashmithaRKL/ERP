package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.accounting.AnnualStatementsQuery;
import lk.dexlanka.erp.accounting.PeriodCloseDemoSeed;
import lk.dexlanka.erp.accounting.YearEndDemoSeed;
import lk.dexlanka.erp.accounting.YearEndQuery;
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
 * The V49 demo data over the other demo seeds: the previous fiscal year (April start) is CLOSED with a posted closing
 * journal after its twelve months were closed from the checklist, the current year is OPEN with a computed checklist,
 * the annual statements of both years reconcile, and the seed is idempotent. Skipped in the first 60 days after the
 * previous year's end, when other seeds may date drafts in it. The demo tenant is removed afterwards.
 */
class YearEndDemoSeedTest extends IntegrationTestBase {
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
    YearEndDemoSeed yearEnd;

    @Autowired
    YearEndQuery years;

    @Autowired
    AnnualStatementsQuery annual;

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

    @Test
    void previousYearIsClosedAndTheCurrentYearIsAWorkingDraft() {
        LocalDate today = Store.today();
        LocalDate previousEnd = LocalDate.of(today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1, 3, 31);
        assumeTrue(
                ChronoUnit.DAYS.between(previousEnd, today) > 60,
                "other demo seeds may date drafts in the fiscal year that just ended");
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
        tx.executeWithoutResult(status -> yearEnd.seed());

        var items = list(years.years(finance), "items");
        assertThat(items.get(0)).containsEntry("current", true).containsEntry("status", "OPEN");
        var previous = items.get(1);
        assertThat(previous)
                .containsEntry("status", "CLOSED")
                .containsEntry("end", previousEnd.toString())
                .containsEntry("latestClosed", true);
        @SuppressWarnings("unchecked")
        var closing = (Map<String, Object>) previous.get("closing");
        assertThat(closing).containsEntry("status", "POSTED");
        assertThat(rows(
                        "SELECT posting_date::text AS d FROM journal_entries WHERE tenant_id=? AND source='CLOSING'",
                        demo))
                .extracting(r -> r.get("d"))
                .containsExactly(previousEnd.toString());
        assertThat(count(
                        "SELECT COUNT(*) FROM period_closings WHERE tenant_id=? AND period_end BETWEEN ? AND ?",
                        demo,
                        previousEnd.minusYears(1).plusDays(1),
                        previousEnd))
                .isEqualTo(12);
        int previousKey = ((Number) previous.get("key")).intValue();
        int currentKey = ((Number) items.get(0).get("key")).intValue();

        // The current year: open, its checklist computed as a working draft.
        var current = years.year(finance, currentKey);
        assertThat(current).containsEntry("status", "OPEN").containsEntry("draft", true);
        assertThat(list(current, "checks")).isNotEmpty();

        // Both years' statements reconcile; the previous year shows the fictional profit, not the closing journal.
        var closedYear = annual.statements(finance, previousKey, false);
        assertThat(closedYear).containsEntry("draft", false).containsEntry("balanced", true);
        var profit = list(list(closedYear, "statements").getFirst(), "lines").stream()
                .filter(l -> "Profit for the year".equals(l.get("label")))
                .findFirst()
                .orElseThrow();
        assertThat((BigDecimal) profit.get("amount")).isEqualByComparingTo("9741389.60");
        var openYear = annual.statements(finance, currentKey, false);
        assertThat(openYear)
                .containsEntry("draft", true)
                .containsEntry("draftLabel", "Draft — year not closed")
                .containsEntry("balanced", true);

        // Idempotent.
        long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", demo);
        tx.executeWithoutResult(status -> yearEnd.seed());
        assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", demo))
                .isEqualTo(keys);
    }
}
