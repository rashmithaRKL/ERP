package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.catalog.RetailDemoSeed;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosCommands;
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
 * The V104 retail catalogue demo seed on top of the base, tax and till seeds: every retail type, categories with
 * subcategories, a supplier, the hamper kit, prices and quick keys, balanced opening stock; everything sells at the
 * demo till (the cake as a cake order), and a second run adds nothing. The demo tenant is removed afterwards.
 */
class RetailDemoSeedTest extends IntegrationTestBase {
    private static final String T = DemoPersonas.TENANT;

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
    RetailDemoSeed retail;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            update("SET LOCAL session_replication_role = replica");
            for (var table : rows(
                    "SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name WHERE c.table_schema=current_schema() AND c.column_name='tenant_id' AND t.table_type='BASE TABLE'")) {
                update("DELETE FROM " + table.get("table_name") + " WHERE tenant_id=?", T);
            }
            update("DELETE FROM tenants WHERE id=?", T);
        });
    }

    @Test
    void everyRetailTypeIsSeededOnceAndSellsAtTheDemoTill() throws Exception {
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> pos.seed());
        tx.executeWithoutResult(status -> retail.seed());

        assertThat(rows(
                        "SELECT type,COUNT(*) AS n FROM items WHERE tenant_id=? AND sku ~ '^(TG|CN|KT|SV|NS|MT)-' GROUP BY type ORDER BY type",
                        T))
                .extracting(r -> r.get("type") + "=" + r.get("n"))
                .containsExactly(
                        "CONSUMABLE=2", "KIT=1", "MADE_TO_ORDER=1", "NON_STOCK=1", "SERVICE=1", "TRADING_GOOD=6");
        assertThat(count("SELECT COUNT(*) FROM item_categories WHERE tenant_id=? AND parent_id IS NOT NULL", T))
                .isGreaterThanOrEqualTo(8);
        assertThat(row(
                        "SELECT i.brand,i.supplier_sku,p.name FROM items i JOIN partners p ON p.id=i.primary_supplier_id WHERE i.tenant_id=? AND i.sku='TG-NOZ-1M'",
                        T))
                .containsEntry("brand", "Sugarcraft Pro")
                .containsEntry("supplier_sku", "ISS-1M")
                .containsEntry("name", "Island Sugarcraft Supplies (demo)");
        assertThat(str(
                        row("SELECT storage_condition FROM items WHERE tenant_id=? AND sku='CN-CREAM'", T),
                        "storage_condition"))
                .isEqualTo("CHILLED");
        assertThat(count("SELECT COUNT(*) FROM item_kit_components WHERE tenant_id=?", T))
                .isEqualTo(3);
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v104-price-%'",
                        T))
                .isEqualTo(15);
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND source_id='V104-OPENING'", T))
                .isEqualTo(8);
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", T))
                .isZero();

        // Idempotent.
        long items = count("SELECT COUNT(*) FROM items WHERE tenant_id=?", T);
        BigDecimal raw = balance("RAW_INVENTORY");
        tx.executeWithoutResult(status -> retail.seed());
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", T)).isEqualTo(items);
        assertThat(balance("RAW_INVENTORY")).isEqualByComparingTo(raw);

        // The demo cashier sells the retail items on the open till session; the cake is booked as a cake order.
        var cashier = DemoPersonas.CASHIER;
        String register = str(row("SELECT id FROM pos_registers WHERE tenant_id=? AND code='FRONT'", T), "id");
        String session = str(row("SELECT id FROM pos_sessions WHERE tenant_id=? AND status='OPEN'", T), "id");
        var cart = new PosCommands.Cart(
                null,
                List.of(
                        line(T, "KT-HAMPER", "pcs", "1"),
                        line(T, "SV-DECOR", "pcs", "1"),
                        line(T, "NS-DELIVERY", "pcs", "1"),
                        line(T, "CN-ICING", "g", "250"),
                        line(T, "CN-CREAM", "ml", "500"),
                        line(T, "TG-BALLOON", "box", "1"),
                        line(T, "TG-NOZ-1M", "pcs", "2")),
                null,
                null,
                null);
        var quote = json(command(cashier, "/api/pos/registers/" + register + "/quote", cart)
                .andExpect(status().isOk()));
        BigDecimal total = dec(quote.get("total_amount"));
        // 2,950 + 1,500 + 600 + 212.50 + 975 + 1,950 + 580.
        assertThat(total).isEqualByComparingTo("8767.50");
        String cash = str(row("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code='CASH'", T), "id");
        var receipt = json(command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session,
                                cart,
                                List.of(new PosCommands.Tender(cash, total, null, null, null)),
                                total,
                                null,
                                null))
                .andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var sale = (Map<String, Object>) receipt.get("sale");
        // Cost from the components and stocked items only: hamper 2 x 140 + 70 + 60, 0.25 kg x 380, 0.5 l x 1,100,
        // 6 x 140, 2 x 120.
        assertThat(decimal("SELECT cost_amount FROM pos_sales WHERE tenant_id=? AND id=?", T, sale.get("id")))
                .isEqualByComparingTo("2135.00");
        String customer = str(
                row("SELECT id FROM partners WHERE tenant_id=? AND type='CUSTOMER' ORDER BY name LIMIT 1", T), "id");
        var cake = new PosCommands.Cart(customer, List.of(line(T, "MT-CAKE", "kg", "2")), null, null, null);
        json(command(
                        cashier,
                        "/api/pos/pickups",
                        new PosCommands.BookPickup(
                                session,
                                "CAKE",
                                Store.today().plusDays(3) + "T16:00",
                                "Two kilograms, gold numbers",
                                BigDecimal.ZERO,
                                new BigDecimal("13000.00"),
                                cake))
                .andExpect(status().isOk()));
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", T))
                .isZero();
    }

    private PosCommands.Line line(String tenant, String sku, String unit, String quantity) {
        String item = str(row("SELECT id FROM items WHERE tenant_id=? AND sku=?", tenant, sku), "id");
        return new PosCommands.Line(item, null, unit, new BigDecimal(quantity), null, null, null);
    }

    private BigDecimal balance(String account) {
        return decimal(
                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account=?", T, account);
    }
}
