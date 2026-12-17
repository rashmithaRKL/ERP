package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.payables.PayablesCommands;
import lk.dexlanka.erp.payables.SupplierPaymentService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.receivables.InvoiceService;
import lk.dexlanka.erp.receivables.ReceiptService;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import lk.dexlanka.erp.sales.SalesCommands;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Fixture of the V28 period-close tests: the general-ledger fixture plus SALES and WAREHOUSE users, a finished good, a
 * raw material, a customer and a supplier, a default 18 % VAT code, and helpers that create the documents the checks
 * look at through the real commands (sales dispatch, customer invoices and receipts, purchase receipts, supplier
 * payments). Most periods end today: the tests are skipped in the minutes around midnight when the database's date
 * and the business date (Asia/Colombo) differ, because the period-close rules use the database's date.
 */
abstract class PeriodCloseTestSupport extends AccountingTestSupport {
    @Autowired
    SalesService sales;

    @Autowired
    InvoiceService invoices;

    @Autowired
    ReceiptService receipts;

    @Autowired
    SupplierPaymentService payments;

    @Autowired
    TaxAdminService taxAdmin;

    Actor salesRep, warehouse;
    String bottle, resin, customer, supplier;

    @BeforeEach
    void closeFixture() {
        String db = s.db().queryForObject("SELECT CURRENT_DATE::text", String.class);
        assumeTrue(today.toString().equals(db), "the database date and the business date differ around midnight");
        salesRep = createUser(t, "SALES");
        warehouse = createUser(t, "WAREHOUSE");
        bottle = id();
        resin = id();
        customer = id();
        supplier = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'FG-B','Bottle','FINISHED_GOOD','pcs',10,0),(?,?,'RM-R','Resin','RAW_MATERIAL','kg',5,0)",
                bottle,
                t,
                resin,
                t);
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days) VALUES(?,?,'Customer Co','CUSTOMER',30),(?,?,'Supplier Co','SUPPLIER',30)",
                customer,
                t,
                supplier,
                t);
        String vat = str(
                taxAdmin.createCode(
                        admin,
                        new TaxCommands.Code(
                                "VAT18",
                                "VAT 18",
                                "BOTH",
                                "STANDARD",
                                null,
                                null,
                                List.of(new TaxCommands.Component("VAT", false, "2020-01-01", bd("18")))),
                        id()),
                "id");
        taxAdmin.updateSettings(admin, new TaxCommands.Settings(false, "PER_LINE", vat, null, null), id());
    }

    // ------------------------------------------------------------------ the checklist

    Map<String, Object> checklist(Actor who, LocalDate end) throws Exception {
        return get(who, "/api/accounting/close/checklist?end=" + end);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    @SuppressWarnings("unchecked")
    static List<String> strings(Map<String, Object> m, String key) {
        return (List<String>) m.get(key);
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

    static String checkStatus(Map<String, Object> checklist, String code) {
        return str(check(checklist, code), "status");
    }

    static BigDecimal amount(Map<String, Object> m, String key) {
        return new BigDecimal(String.valueOf(m.get(key)));
    }

    static long number(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).longValue();
    }

    /** Ids of the tenant's active required tasks. */
    List<String> requiredTasks() {
        return rows("SELECT id FROM period_close_tasks WHERE tenant_id=? AND active AND required ORDER BY position", t)
                .stream()
                .map(r -> str(r, "id"))
                .toList();
    }

    ResultActions signOff(Actor who, LocalDate end, String task, boolean done, String note, String key)
            throws Exception {
        return command(
                who,
                "/api/accounting/close/periods/" + end + "/tasks/" + task,
                new PeriodCloseCommands.SignOff(done, note),
                key);
    }

    void signRequired(LocalDate end) throws Exception {
        for (String task : requiredTasks())
            signOff(finance, end, task, true, null, id()).andExpect(status().isOk());
    }

    ResultActions close(Actor who, LocalDate end, String key) throws Exception {
        return command(
                who, "/api/accounting/close/periods/" + end + "/close", new PeriodCloseCommands.Close(null), key);
    }

    // ------------------------------------------------------------------ documents

    /** A confirmed sales order of the customer for {@code quantity} bottles, dispatched from a fresh lot. */
    String delivery(String quantity, String price, String reference) {
        String so = str(
                sales.create(
                        salesRep,
                        new SalesCommands.Order(
                                customer,
                                "PO-1",
                                today.plusDays(5).toString(),
                                "",
                                List.of(new SalesCommands.Line(null, bottle, bd(quantity), bd(price), null))),
                        id()),
                "id");
        sales.confirm(salesRep, so, id());
        var line = row("SELECT id FROM sales_order_lines WHERE tenant_id=? AND sales_order_id=?", t, so);
        String lot = openingStock(admin, bottle, tenant.finishedWarehouse(), quantity, "10");
        sales.dispatchLine(
                warehouse,
                so,
                str(line, "id"),
                new SalesCommands.DispatchLine(reference, List.of(new SalesCommands.Allocation(lot, bd(quantity)))),
                id());
        return str(row("SELECT id FROM deliveries WHERE tenant_id=? AND reference=?", t, reference), "id");
    }

    /** A draft customer invoice of one freight charge, dated {@code date}. */
    String draftInvoice(LocalDate date) throws Exception {
        if (count("SELECT COUNT(*) FROM gl_accounts WHERE tenant_id=? AND code='FREIGHT_INCOME'", t) == 0)
            command(
                            finance,
                            "/api/accounting/accounts",
                            new AccountingCommands.Account(
                                    "FREIGHT_INCOME",
                                    "Freight income",
                                    "INCOME",
                                    false,
                                    false,
                                    accountId(t, "INCOME"),
                                    ""))
                    .andExpect(status().isOk());
        return str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(
                                customer,
                                date.toString(),
                                null,
                                "REF",
                                "",
                                List.of(new ReceivablesCommands.InvoiceLine(
                                        null, "Freight", bd("1"), "ea", bd("500"), null, null, "FREIGHT_INCOME"))),
                        id()),
                "id");
    }

    /** A customer receipt on {@code date} applied to nothing: an advance. */
    void customerAdvance(LocalDate date, String amount) {
        receipts.record(
                finance,
                new ReceivablesCommands.Receipt(
                        customer,
                        date.toString(),
                        bd(amount),
                        "BANK_TRANSFER",
                        null,
                        "TT-" + id().substring(0, 8),
                        "",
                        List.of()),
                id());
    }

    /** A supplier payment on {@code date} without allocations (an advance once posted); returns its id. */
    String supplierPayment(LocalDate date, String amount) {
        return str(
                payments.create(
                        finance,
                        new PayablesCommands.Payment(
                                supplier,
                                date.toString(),
                                bd(amount),
                                "BANK_TRANSFER",
                                null,
                                "TRF-" + id().substring(0, 8),
                                "",
                                List.of()),
                        id()),
                "id");
    }

    /** A purchase of resin received into quarantine (Dr RAW_INVENTORY / Cr GRNI). */
    void purchaseReceipt(String quantity, String unitCost) throws Exception {
        String po = str(
                json(command(
                                planner,
                                "/api/purchases",
                                new ProcurementCommands.Purchase(
                                        supplier, resin, bd(quantity), bd(unitCost), today.toString()))
                        .andExpect(status().isOk())),
                "id");
        command(admin, "/api/purchases/" + po + "/approve", null).andExpect(status().isOk());
        command(
                        warehouse,
                        "/api/purchases/" + po + "/receive",
                        new ProcurementCommands.Receive(
                                bd(quantity), tenant.rawWarehouse(), "LOT-" + po.substring(0, 6)))
                .andExpect(status().isOk());
    }

    /** Checks that are not OK, as {@code CODE:STATUS}. */
    static List<String> exceptions(Map<String, Object> checklist) {
        return list(checklist, "checks").stream()
                .filter(c -> !"OK".equals(c.get("status")))
                .map(c -> c.get("code") + ":" + c.get("status"))
                .toList();
    }

    static void assertOk(Map<String, Object> checklist, String... codes) {
        for (String code : codes)
            assertThat(checkStatus(checklist, code)).as(code).isEqualTo("OK");
    }

    static LocalDate today() {
        return Store.today();
    }
}
