package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.pos.PosDemoSeed;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxDemoSeed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V84 point-of-sale demo seed on top of the base and tax demo seeds: the cashier persona, register "Front counter"
 * on the finished-goods warehouse, the price book with the delivery charge, a closed session (cash, card, split and
 * on-account sales, a return and a Rs. 20 shortage) and an open session with a parked sale; idempotent on a second run.
 * The demo tenant is removed afterwards.
 */
class PosDemoSeedTest extends IntegrationTestBase {
    @Autowired
    ManufacturingService mo;

    @Autowired
    ProcurementService procurement;

    @Autowired
    QualityService quality;

    @Autowired
    SalesService sales;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    PosDemoSeed pos;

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

    @Test
    void aClosedDayAndAnOpenSessionWithAParkedSaleOnce() {
        String demo = DemoPersonas.TENANT;
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> pos.seed());

        assertThat(row("SELECT role,email FROM users WHERE id=?", DemoPersonas.CASHIER.id()))
                .containsEntry("role", "CASHIER")
                .containsEntry("email", "demo.cashier@dexlanka.test");
        assertThat(row("SELECT name,warehouse_id FROM pos_registers WHERE tenant_id=? AND code='FRONT'", demo))
                .containsEntry("name", "Front counter")
                .containsEntry("warehouse_id", "demo-finished");
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_price_entries WHERE tenant_id=? AND kind='CHARGE' AND name='Delivery charge'",
                        demo))
                .isEqualTo(1);
        assertThat(rows("SELECT status,variance FROM pos_sessions WHERE tenant_id=? ORDER BY number", demo))
                .extracting(r -> r.get("status") + ":"
                        + (r.get("variance") == null
                                ? ""
                                : dec(r.get("variance")).setScale(2)))
                .containsExactly("CLOSED:-20.00", "OPEN:");
        assertThat(rows(
                        "SELECT string_agg(t.type,'+' ORDER BY t.type) AS kinds FROM pos_sale_tenders t WHERE t.tenant_id=? GROUP BY t.sale_id ORDER BY 1",
                        demo))
                .extracting(r -> r.get("kinds"))
                .containsExactlyInAnyOrder("CASH", "CARD", "CARD+CASH", "ON_ACCOUNT");
        assertThat(count("SELECT COUNT(*) FROM pos_returns WHERE tenant_id=?", demo))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM pos_parked_sales WHERE tenant_id=? AND status='PARKED'", demo))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=? AND customer_reference LIKE 'FC-%'",
                        demo))
                .isEqualTo(1);
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", demo))
                .isZero();
        // Bakery POS audit F02: both Rs. 5,000 floats come from CASH, so the seed funds one float of opening cash
        // first.
        // Before that fix cash on hand ended at -5,000 + 6,164 (the first shift's count) - 5,000 = Rs. -3,836.
        assertThat(cashJournal(demo, "Demonstration shop opening cash")).isEqualByComparingTo("5000");
        assertThat(cashJournal(demo, "Opening float of till session %")).isEqualByComparingTo("-10000");
        assertThat(cashJournal(demo, "Close of till session %")).isEqualByComparingTo("6164");
        assertThat(balance(demo, "CASH")).isEqualByComparingTo("1164");
        assertThat(balance(demo, "POS_CASH")).isEqualByComparingTo("5000");
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_manager_pins WHERE tenant_id=? AND user_id=?",
                        demo,
                        DemoPersonas.ADMIN.id()))
                .isEqualTo(1);
        assertThat(PosDemoSeed.DEMO_PIN).hasSize(6);

        // Idempotent.
        tx.executeWithoutResult(status -> pos.seed());
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", demo))
                .isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM pos_registers WHERE tenant_id=?", demo))
                .isEqualTo(1);
        assertThat(balance(demo, "CASH")).isEqualByComparingTo("1164");
    }

    private java.math.BigDecimal balance(String tenant, String account) {
        return decimal(
                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account=?",
                tenant,
                account);
    }

    /** The signed CASH movement of the tenant's journals whose description matches. */
    private java.math.BigDecimal cashJournal(String tenant, String description) {
        return decimal("""
                SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id
                WHERE l.tenant_id=? AND l.account='CASH' AND e.description LIKE ?""", tenant, description);
    }
}
