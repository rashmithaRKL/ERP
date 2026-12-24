package lk.dexlanka.erp.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-28a scenario F (TST-021): two companies of one tenant cannot read or change each other's documents. The same
 * administrator works in the primary company (A) and in a second company (B) created through the API; every read of
 * the other company's record answers 404, lists and {@code /api/state} leave it out, and every write answers 404.
 * Master data (items, partners) is shared.
 */
@SuppressWarnings("unchecked")
class CompanyIsolationTest extends IntegrationTestBase {
    @Autowired
    PlatformTransactionManager transactions;

    TestTenant tenant;
    String t;
    String companyB;
    String product;
    String material;
    String customer;
    String supplier;
    Actor admin;
    Actor a;
    Actor b;

    @BeforeEach
    void twoCompanies() throws Exception {
        tenant = createTenant("Group with two companies");
        t = tenant.id();
        admin = createUser(t, "ADMIN");
        companyB = str(
                json(command(admin, "/api/admin/companies", Map.of("code", "EXPORT", "name", "Export Lanka (Pvt) Ltd"))
                        .andExpect(status().isOk())),
                "id");
        a = admin.inCompany(t, "ADMIN");
        b = admin.inCompany(companyB, "ADMIN");
        product = id();
        material = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'FG-1','Bottle','FINISHED_GOOD','pcs',10,0),(?,?,'RM-1','Resin','RAW_MATERIAL','kg',5,0)",
                product,
                t,
                material,
                t);
        customer = id();
        supplier = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Shared customer','CUSTOMER'),(?,?,'Shared supplier','SUPPLIER')",
                customer,
                t,
                supplier,
                t);
    }

    @Test
    void everyTenantHasAPrimaryCompanyAndEveryUserAHomeMembership() throws Exception {
        assertThat(row("SELECT * FROM companies WHERE id=?", t))
                .containsEntry("tenant_id", t)
                .containsEntry("code", "MAIN")
                .containsEntry("active", true);
        assertThat(row("SELECT role FROM company_memberships WHERE company_id=? AND user_id=?", t, admin.id()))
                .containsEntry("role", "ADMIN");
        assertThat(row("SELECT role FROM company_memberships WHERE company_id=? AND user_id=?", companyB, admin.id()))
                .containsEntry("role", "ADMIN");
        // The backfill and the triggers leave no tenant without its primary company and no user without a home
        // membership carrying the user's role.
        assertThat(count("SELECT COUNT(*) FROM tenants x WHERE NOT EXISTS (SELECT 1 FROM companies c WHERE c.id=x.id)"))
                .isZero();
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM users u WHERE NOT EXISTS (SELECT 1 FROM company_memberships m WHERE m.company_id=u.default_company_id AND m.user_id=u.id AND m.role=u.role)"))
                .isZero();
        var planner = createUser(t, "PLANNER");
        update("UPDATE users SET role='SALES' WHERE id=?", planner.id());
        assertThat(row("SELECT role FROM company_memberships WHERE company_id=? AND user_id=?", t, planner.id()))
                .containsEntry("role", "SALES");

        var me = json(query(b, "/api/auth/me").andExpect(status().isOk()));
        assertThat((Map<String, Object>) me.get("company")).containsEntry("code", "EXPORT");
        assertThat((List<Object>) me.get("companies")).hasSize(2);
        var single = json(query(planner, "/api/auth/me").andExpect(status().isOk()));
        assertThat((Map<String, Object>) single.get("company")).containsEntry("id", t);
        assertThat((List<Object>) single.get("companies")).hasSize(1);
    }

    @Test
    void salesAndPurchaseOrdersOfOneCompanyAre404InTheOther() throws Exception {
        String soA = salesOrder(a);
        String soB = salesOrder(b);
        assertThat(companyOf("sales_orders", soA)).isEqualTo(t);
        assertThat(companyOf("sales_orders", soB)).isEqualTo(companyB);
        assertThat(companyOf("sales_order_lines", null, "sales_order_id", soB)).isEqualTo(companyB);

        assertThat(ids(query(b, "/api/sales/orders?limit=50"))).containsExactly(soB);
        assertThat(ids(query(a, "/api/sales/orders?limit=50"))).containsExactly(soA);
        query(b, "/api/sales/orders/" + soA).andExpect(status().isNotFound());
        query(a, "/api/sales/orders/" + soA).andExpect(status().isOk());
        command(b, "/api/sales/orders/" + soA + "/confirm", null).andExpect(status().isNotFound());
        command(b, "/api/sales/orders/" + soA + "/cancel", Map.of("reason", "Not ours"))
                .andExpect(status().isNotFound());
        assertThat(row("SELECT status FROM sales_orders WHERE id=?", soA)).containsEntry("status", "DRAFT");

        String poA = purchaseOrder(a);
        String poB = purchaseOrder(b);
        assertThat(ids(query(b, "/api/purchases/orders?limit=50"))).containsExactly(poB);
        query(b, "/api/purchases/orders/" + poA).andExpect(status().isNotFound());
        command(b, "/api/purchases/orders/" + poA + "/submit", null).andExpect(status().isNotFound());
        query(a, "/api/purchases/orders/" + poA).andExpect(status().isOk());

        // The workspace snapshot of each company holds its own documents only.
        var state = json(query(b, "/api/state").andExpect(status().isOk()));
        assertThat(((List<Object>) state.get("sales")).stream().map(r -> ((Map<String, Object>) r).get("id")))
                .containsExactly(soB);
        assertThat(((List<Object>) state.get("purchases")).stream().map(r -> ((Map<String, Object>) r).get("id")))
                .containsExactly(poB);
        // The audit trail of B does not show A's documents.
        var audit = json(query(b, "/api/admin/audit?limit=200").andExpect(status().isOk()));
        assertThat(audit.toString()).doesNotContain(soA).doesNotContain(poA);
    }

    @Test
    void ledgerPaymentsAndReceiptsOfOneCompanyAre404InTheOther() throws Exception {
        String jvA = journal(a);
        String jvB = journal(b);
        assertThat(ids(query(b, "/api/accounting/journals?limit=50"))).containsExactly(jvB);
        query(b, "/api/accounting/journals/" + jvA).andExpect(status().isNotFound());
        command(b, "/api/accounting/journals/" + jvA + "/submit", null).andExpect(status().isNotFound());

        String payA = str(json(command(a, "/api/payables/payments", payment()).andExpect(status().isOk())), "id");
        query(b, "/api/payables/payments/" + payA).andExpect(status().isNotFound());
        command(b, "/api/payables/payments/" + payA + "/submit", null).andExpect(status().isNotFound());
        assertThat(ids(query(b, "/api/payables/payments?limit=50"))).doesNotContain(payA);

        String rcA = str(
                json(command(a, "/api/receivables/receipts", receipt("2500")).andExpect(status().isOk())), "id");
        query(b, "/api/receivables/receipts/" + rcA).andExpect(status().isNotFound());
        assertThat(ids(query(b, "/api/receivables/receipts?limit=50"))).doesNotContain(rcA);
        // The receipt's posting belongs to company A, every line of it too.
        String entry = str(row("SELECT entry_id FROM customer_receipts WHERE id=?", rcA), "entry_id");
        assertThat(companyOf("journal_entries", entry)).isEqualTo(t);
        assertThat(count("SELECT COUNT(*) FROM journal_lines WHERE entry_id=? AND company_id<>?", entry, t))
                .isZero();

        // The database refuses a line of company B on A's entry, whatever the API does.
        assertThatThrownBy(() -> inCompany(
                        b,
                        () -> update(
                                "INSERT INTO journal_lines(id,tenant_id,entry_id,account,debit,credit) VALUES(?,?,?,'CASH',1,0)",
                                id(),
                                t,
                                entry)))
                .hasMessageContaining("another company");
    }

    @Test
    void stockOfOneCompanyIsInvisibleAndCannotBeAdjustedFromTheOther() throws Exception {
        String lotA = openingStock(admin, material, tenant.rawWarehouse(), "10", "5");
        assertThat(companyOf("lots", lotA)).isEqualTo(t);
        assertThat(companyOf("stock_balances", null, "lot_id", lotA)).isEqualTo(t);
        String lotB = id();
        inCompany(b, () -> {
            update(
                    "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost) VALUES(?,?,?,?,?,'RELEASED','OPENING','TEST',5)",
                    lotB,
                    t,
                    "OPEN-B-" + lotB.substring(0, 6),
                    material,
                    tenant.rawWarehouse());
            s.journal(
                    b,
                    "OPENING",
                    "Opening B",
                    "RAW_INVENTORY",
                    "OPENING_EQUITY",
                    s.ledger(b, lotB, bd("4"), "OPENING", "TEST_OPENING"));
        });
        assertThat(companyOf("lots", lotB)).isEqualTo(companyB);
        assertThat(companyOf("stock_ledger", null, "lot_id", lotB)).isEqualTo(companyB);

        assertThat(ids(query(b, "/api/inventory/lots?limit=50"))).containsExactly(lotB);
        query(b, "/api/inventory/lots/" + lotA).andExpect(status().isNotFound());
        query(a, "/api/inventory/lots/" + lotA).andExpect(status().isOk());
        command(
                        b,
                        "/api/inventory/adjustments",
                        Map.of(
                                "reason",
                                "DAMAGE",
                                "lines",
                                List.of(Map.of("kind", "DECREASE", "lotId", lotA, "quantity", 1))))
                .andExpect(status().isNotFound());
        assertThat(decimal("SELECT quantity FROM stock_balances WHERE lot_id=?", lotA))
                .isEqualByComparingTo("10");
        var state = json(query(b, "/api/state").andExpect(status().isOk()));
        assertThat(((List<Object>) state.get("lots")).stream().map(r -> ((Map<String, Object>) r).get("id")))
                .containsExactly(lotB);
    }

    @Test
    void periodsApprovalPoliciesAndTaxRegistrationArePerCompany() throws Exception {
        // Closing today's period in A refuses A's postings dated today, not B's.
        command(a, "/api/admin/periods/close", Map.of("endDate", Store.today().toString()))
                .andExpect(status().isOk());
        command(a, "/api/receivables/receipts", receipt("100")).andExpect(status().isConflict());
        command(b, "/api/receivables/receipts", receipt("100")).andExpect(status().isOk());
        var periodsB = json(query(b, "/api/admin/periods").andExpect(status().isOk()));
        assertThat(periodsB).containsEntry("latestClosed", null).containsEntry("postingBlocked", false);
        assertThat((List<Object>) periodsB.get("items")).isEmpty();
        assertThat(json(query(a, "/api/admin/periods").andExpect(status().isOk())))
                .containsEntry("latestClosed", Store.today().toString());

        command(
                        a,
                        "/api/admin/approval-policies/PURCHASE_ORDER",
                        Map.of("approvalRequired", true, "amountThreshold", 12345, "approverRoles", List.of("PLANNER")))
                .andExpect(status().isOk());
        assertThat(policy(a, "PURCHASE_ORDER")).containsEntry("customized", true);
        assertThat(policy(b, "PURCHASE_ORDER")).containsEntry("customized", false);

        command(
                        a,
                        "/api/tax/ird/profile",
                        Map.of("companyTin", "123456789", "vatFiling", "QUARTERLY", "ssclActivity", "MANUFACTURE"))
                .andExpect(status().isOk());
        command(
                        b,
                        "/api/tax/ird/profile",
                        Map.of("companyTin", "987654321", "vatFiling", "MONTHLY", "ssclActivity", "WHOLESALE_RETAIL"))
                .andExpect(status().isOk());
        assertThat(json(query(a, "/api/tax/ird/profile").andExpect(status().isOk())))
                .containsEntry("company_tin", "123456789")
                .containsEntry("vat_filing", "QUARTERLY");
        assertThat(json(query(b, "/api/tax/ird/profile").andExpect(status().isOk())))
                .containsEntry("company_tin", "987654321")
                .containsEntry("vat_filing", "MONTHLY");
        assertThat(count("SELECT COUNT(*) FROM tax_settings WHERE tenant_id=?", t))
                .isEqualTo(2);

        // The credit policy shown with the approval policies is per company too.
        command(a, "/api/sales/credit-policy", Map.of("policy", "BLOCK_CONFIRM"))
                .andExpect(status().isOk());
        assertThat(json(query(a, "/api/sales/credit-policy").andExpect(status().isOk())))
                .containsEntry("policy", "BLOCK_CONFIRM");
        assertThat(json(query(b, "/api/sales/credit-policy").andExpect(status().isOk())))
                .containsEntry("policy", "WARN")
                .containsEntry("customized", false);
    }

    @Test
    void anIdempotencyKeyOfOneCompanyIsNotReplayedInAnother() throws Exception {
        var body = Map.of(
                "customerId",
                customer,
                "dueDate",
                Store.today().plusDays(10).toString(),
                "lines",
                List.of(Map.of("productId", product, "quantity", 5, "unitPrice", 100)));
        String key = id();
        String soA = str(json(command(a, "/api/sales/orders", body, key).andExpect(status().isOk())), "id");
        // The same request with the same key in B is refused rather than answered with A's order.
        var replay = command(b, "/api/sales/orders", body, key).andExpect(status().isConflict());
        assertThat(replay.andReturn().getResponse().getContentAsString()).doesNotContain(soA);
        assertThat(str(json(command(a, "/api/sales/orders", body, key).andExpect(status().isOk())), "id"))
                .isEqualTo(soA);
        assertThat(count("SELECT COUNT(*) FROM sales_orders WHERE tenant_id=?", t))
                .isEqualTo(1);
    }

    @Test
    void anOpeningStockImportIsRecordedInTheSessionCompany() throws Exception {
        String file = "item_sku,warehouse_code,quantity,unit_cost\nRM-1," + warehouseCode() + ",8,5\n";
        var batch = json(command(
                        a,
                        "/api/admin/imports/opening-stock/commit",
                        Map.of("fileName", "opening.csv", "content", file))
                .andExpect(status().isOk()));
        assertThat(batch).containsEntry("duplicate", false);
        assertThat(companyOf("import_batches", str(batch, "id"))).isEqualTo(t);
        var history = json(query(b, "/api/admin/imports?limit=50").andExpect(status().isOk()));
        assertThat((List<Object>) history.get("items")).isEmpty();
        // The same file in B is B's own opening stock, not a duplicate of A's.
        var inB = json(command(
                        b,
                        "/api/admin/imports/opening-stock/commit",
                        Map.of("fileName", "opening.csv", "content", file))
                .andExpect(status().isOk()));
        assertThat(inB).containsEntry("duplicate", false);
        assertThat(companyOf("import_batches", str(inB, "id"))).isEqualTo(companyB);
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND company_id=?", t, companyB))
                .isEqualTo(1);
    }

    private String warehouseCode() {
        return str(row("SELECT code FROM warehouses WHERE tenant_id=? AND id=?", t, tenant.rawWarehouse()), "code");
    }

    // ------------------------------------------------------------------ helpers

    private String salesOrder(Actor who) throws Exception {
        var body = Map.of(
                "customerId",
                customer,
                "dueDate",
                Store.today().plusDays(10).toString(),
                "lines",
                List.of(Map.of("productId", product, "quantity", 5, "unitPrice", 100)));
        return str(json(command(who, "/api/sales/orders", body).andExpect(status().isOk())), "id");
    }

    private String purchaseOrder(Actor who) throws Exception {
        var body = Map.of(
                "supplierId",
                supplier,
                "dueDate",
                Store.today().plusDays(10).toString(),
                "lines",
                List.of(Map.of("itemId", material, "quantity", 20, "unitCost", 5)));
        return str(json(command(who, "/api/purchases/orders", body).andExpect(status().isOk())), "id");
    }

    private String journal(Actor who) throws Exception {
        var body = Map.of(
                "postingDate",
                Store.today().toString(),
                "narration",
                "Company journal",
                "lines",
                List.of(Map.of("account", "CASH", "debit", 50), Map.of("account", "BANK", "credit", 50)));
        return str(json(command(who, "/api/accounting/journals", body).andExpect(status().isOk())), "id");
    }

    private Map<String, Object> payment() {
        return Map.of(
                "supplierId",
                supplier,
                "paymentDate",
                Store.today().toString(),
                "amount",
                750,
                "method",
                "BANK_TRANSFER",
                "allocations",
                List.of());
    }

    private Map<String, Object> receipt(String amount) {
        return Map.of(
                "customerId",
                customer,
                "receiptDate",
                Store.today().toString(),
                "amount",
                new BigDecimal(amount),
                "method",
                "BANK_TRANSFER");
    }

    private Map<String, Object> policy(Actor who, String type) throws Exception {
        return ((List<Object>) json(query(who, "/api/admin/approval-policies").andExpect(status().isOk()))
                        .get("items"))
                .stream()
                        .map(p -> (Map<String, Object>) p)
                        .filter(p -> type.equals(p.get("documentType")))
                        .findFirst()
                        .orElseThrow();
    }

    private List<Object> ids(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return ((List<Object>) json(result.andExpect(status().isOk())).get("items"))
                .stream().map(r -> ((Map<String, Object>) r).get("id")).toList();
    }

    private String companyOf(String table, String id) {
        return companyOf(table, null, "id", id);
    }

    private String companyOf(String table, String unused, String column, String value) {
        return str(
                row("SELECT company_id FROM " + table + " WHERE tenant_id=? AND " + column + "=? LIMIT 1", t, value),
                "company_id");
    }

    /** Runs {@code work} in one transaction whose workspace and database company are {@code who}'s, as a command does. */
    private void inCompany(Actor who, Runnable work) {
        TenantContext.run(
                who.tenant(),
                () -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    s.lock(who);
                    work.run();
                }));
    }
}
