package lk.dexlanka.erp.payables;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.procurement.PurchaseOrderService;
import lk.dexlanka.erp.procurement.ReceivingService;
import lk.dexlanka.erp.procurement.SupplierInvoiceService;
import lk.dexlanka.erp.procurement.SupplierReturnService;
import lk.dexlanka.erp.quality.QualityCommands;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A tenant for payables: administrators, two accountants (FINANCE), two planners, warehouse, quality, sales and viewer
 * users; resin (kg, purchase conversion 1 bag = 22.5 kg, a fractional factor) and cartons (pcs, 1 box = 3 pcs); a
 * tax-registered supplier, a supplier that is not registered for tax, both with a purchase VAT code VAT18 (18 %) on
 * the resin, and an expense account UTILITIES for invoices without a purchase order.
 */
abstract class PayablesFixture extends IntegrationTestBase {
    @Autowired
    PurchaseOrderService orders;

    @Autowired
    ReceivingService receiving;

    @Autowired
    SupplierInvoiceService poInvoices;

    @Autowired
    SupplierReturnService returns;

    @Autowired
    QualityService quality;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    PayableInvoiceService invoices;

    @Autowired
    SupplierPaymentService payments;

    @Autowired
    PaymentRunService runs;

    @Autowired
    PayablesQuery query;

    String t, raw, resin, carton, supplier, unregistered, vat;
    Actor admin, admin2, finance, finance2, planner, planner2, warehouse, qa, sales, viewer;

    @BeforeEach
    void payablesFixture() {
        var tenant = createTenant("Payables fixture");
        t = tenant.id();
        raw = tenant.rawWarehouse();
        admin = createUser(t, "ADMIN");
        admin2 = createUser(t, "ADMIN");
        finance = createUser(t, "FINANCE");
        finance2 = createUser(t, "FINANCE");
        planner = createUser(t, "PLANNER");
        planner2 = createUser(t, "PLANNER");
        warehouse = createUser(t, "WAREHOUSE");
        qa = createUser(t, "QUALITY");
        sales = createUser(t, "SALES");
        viewer = createUser(t, "VIEWER");
        resin = id();
        carton = id();
        supplier = id();
        unregistered = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level,lead_time_days) VALUES(?,?,'RM-P','PET resin','RAW_MATERIAL','kg',10,0,7),(?,?,'PK-P','Carton','PACKAGING','pcs',30,0,3)",
                resin,
                t,
                carton,
                t);
        update(
                "INSERT INTO item_unit_conversions(id,tenant_id,item_id,unit_code,factor,purchase,sales) VALUES(?,?,?,'bag',22.5,true,false),(?,?,?,'box',3,true,false)",
                id(),
                t,
                resin,
                id(),
                t,
                carton);
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days) VALUES(?,?,'Registered Polymers','SUPPLIER',30),(?,?,'Backyard Supplies','SUPPLIER',14)",
                supplier,
                t,
                unregistered,
                t);
        update(
                "INSERT INTO gl_accounts(id,tenant_id,code,name,type) VALUES(?,?,'UTILITIES','Electricity and water','EXPENSE')",
                id(),
                t);
        vat = str(
                taxAdmin.createCode(
                        admin,
                        new TaxCommands.Code(
                                "VAT18",
                                "VAT 18 %",
                                "PURCHASES",
                                "STANDARD",
                                null,
                                null,
                                List.of(new TaxCommands.Component("VAT", false, "2020-01-01", new BigDecimal("18")))),
                        id()),
                "id");
        taxAdmin.updateItemTax(admin, resin, new TaxCommands.ItemTax(null, vat), id());
        taxAdmin.updatePartnerTax(admin, supplier, new TaxCommands.PartnerTax(true, null, null, null, vat), id());
        taxAdmin.updatePartnerTax(admin, unregistered, new TaxCommands.PartnerTax(false, null, null, null, vat), id());
    }

    // ------------------------------------------------------------------ purchasing

    /** An approved purchase order of one line in {@code unit} at {@code cost} per unit. */
    String approvedOrder(String supplierId, String item, String quantity, String unit, String cost) {
        String po = str(
                orders.create(
                        planner,
                        new ProcurementCommands.Order(
                                supplierId,
                                "Q-1",
                                LocalDate.now().plusDays(7).toString(),
                                "",
                                List.of(new ProcurementCommands.OrderLine(
                                        null, item, bd(quantity), unit, bd(cost), null))),
                        id()),
                "id");
        orders.submit(planner, po, id());
        orders.approve(planner2, po, id());
        return po;
    }

    /** Receives {@code quantity} of the order's line 1 in {@code unit} and passes QC; returns the receipt id. */
    String releasedReceipt(String po, String quantity, String unit) {
        String line = str(
                row(
                        "SELECT id FROM purchase_order_lines WHERE tenant_id=? AND purchase_order_id=? AND line_no=1",
                        t,
                        po),
                "id");
        var result = receiving.receive(
                warehouse,
                po,
                new ProcurementCommands.GoodsReceipt(
                        raw,
                        "DN-" + id().substring(0, 6),
                        List.of(new ProcurementCommands.ReceiptLine(line, bd(quantity), unit, null))),
                id());
        @SuppressWarnings("unchecked")
        var receipt = ((List<Map<String, Object>>) result.get("receipts")).getFirst();
        var inspection = row("SELECT id FROM inspections WHERE tenant_id=? AND lot_id=?", t, receipt.get("lotId"));
        quality.inspect(qa, str(inspection, "id"), new QualityCommands.Inspect("PASSED", "Incoming check", null), id());
        return str(receipt, "id");
    }

    static ProcurementCommands.InvoiceLine poLine(String receipt, String quantity, String unit, String price) {
        return new ProcurementCommands.InvoiceLine(receipt, bd(quantity), bd(price), unit, null);
    }

    /** Posts a purchase-order invoice as the accountant dated {@code date} (due date by payment days unless given). */
    Map<String, Object> poInvoice(
            String po, String reference, String date, String due, ProcurementCommands.InvoiceLine... lines) {
        return poInvoices.match(
                finance, po, new ProcurementCommands.SupplierInvoice(reference, date, null, List.of(lines), due), id());
    }

    // ------------------------------------------------------------------ payables

    static PayablesCommands.ExpenseLine expense(String description, String account, String amount, String code) {
        return new PayablesCommands.ExpenseLine(description, account, bd(amount), code);
    }

    /** An invoice without a purchase order, dated {@code date} and due on {@code due} (null: payment days). */
    Map<String, Object> expenseInvoice(
            String supplierId, String reference, String date, String due, PayablesCommands.ExpenseLine... lines) {
        return invoices.createExpense(
                finance,
                new PayablesCommands.ExpenseInvoice(supplierId, reference, date, due, "", List.of(lines)),
                id());
    }

    static PayablesCommands.Allocation alloc(String invoice, String amount) {
        return new PayablesCommands.Allocation(invoice, bd(amount));
    }

    PayablesCommands.Payment payment(
            String supplierId, String date, String amount, PayablesCommands.Allocation... allocations) {
        return new PayablesCommands.Payment(
                supplierId,
                date,
                bd(amount),
                "BANK_TRANSFER",
                null,
                "TRF-" + id().substring(0, 8),
                "",
                List.of(allocations));
    }

    /** Creates a draft as {@code creator}; returns its id. */
    String draftPayment(Actor creator, PayablesCommands.Payment c) {
        return str(payments.create(creator, c, id()), "id");
    }

    /** Creates, submits (as the creator) and approves (as {@code approver}) a payment; returns its id. */
    String postedPayment(Actor creator, Actor approver, PayablesCommands.Payment c) {
        String id = draftPayment(creator, c);
        payments.submit(creator, id, id());
        payments.approve(approver, id, id());
        return id;
    }

    static String today() {
        return LocalDate.now(lk.dexlanka.erp.platform.Store.BUSINESS_ZONE).toString();
    }

    static String daysAgo(int days) {
        return LocalDate.now(lk.dexlanka.erp.platform.Store.BUSINESS_ZONE)
                .minusDays(days)
                .toString();
    }

    // ------------------------------------------------------------------ accounting

    /** Net movement of one account for this tenant (debit positive), optionally for one journal reference. */
    BigDecimal account(String account, String reference) {
        return decimal(
                "SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id WHERE l.tenant_id=? AND l.account=? AND (?::text IS NULL OR e.reference=?)",
                t,
                account,
                reference,
                reference);
    }

    BigDecimal journalImbalance() {
        return decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", t);
    }

    BigDecimal open(String invoiceId) {
        return dec(row(
                        "SELECT si.total_amount-COALESCE((SELECT SUM(amount) FROM payable_allocations x WHERE x.tenant_id=si.tenant_id AND x.invoice_id=si.id),0) AS open FROM supplier_invoices si WHERE si.tenant_id=? AND si.id=?",
                        t,
                        invoiceId)
                .get("open"));
    }
}
