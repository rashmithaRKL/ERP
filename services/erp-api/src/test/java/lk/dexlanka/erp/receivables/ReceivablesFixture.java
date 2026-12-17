package lk.dexlanka.erp.receivables;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.sales.ReturnsService;
import lk.dexlanka.erp.sales.SalesCommands;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Shared fixture for the V26 receivables tests: a tenant (standard chart from the tenant trigger) with an ADMIN, two
 * FINANCE users, SALES, WAREHOUSE, PLANNER and VIEWER users, two finished goods (bottle, cap; pcs), two customers and a
 * standard 18 % VAT code that is the tenant's default sales code (tax-exclusive prices, per-line rounding), plus
 * helpers that confirm and dispatch sales orders through the real sales commands and create invoices, credit notes and
 * receipts through the receivables services.
 */
abstract class ReceivablesFixture extends IntegrationTestBase {
    @Autowired
    SalesService sales;

    @Autowired
    ReturnsService returns;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    InvoiceService invoices;

    @Autowired
    CreditNoteService creditNotes;

    @Autowired
    ReceiptService receipts;

    @Autowired
    ReceivablesQuery query;

    @Autowired
    StatementQuery statements;

    TestTenant tenant;
    String t, bottle, cap, customer, other, finished, vat;
    Actor admin, finance, finance2, salesRep, warehouse, planner, viewer;
    LocalDate today;

    @BeforeEach
    void receivablesFixture() {
        tenant = createTenant("Receivables fixture");
        t = tenant.id();
        finished = tenant.finishedWarehouse();
        admin = createUser(t, "ADMIN");
        finance = createUser(t, "FINANCE");
        finance2 = createUser(t, "FINANCE");
        salesRep = createUser(t, "SALES");
        warehouse = createUser(t, "WAREHOUSE");
        planner = createUser(t, "PLANNER");
        viewer = createUser(t, "VIEWER");
        today = Store.today();
        bottle = id();
        cap = id();
        customer = id();
        other = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'FG-B','Bottle','FINISHED_GOOD','pcs',10,0),(?,?,'FG-C','Cap','FINISHED_GOOD','pcs',2,0)",
                bottle,
                t,
                cap,
                t);
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days) VALUES(?,?,'Customer Co','CUSTOMER',30),(?,?,'Other Co','CUSTOMER',15)",
                customer,
                t,
                other,
                t);
        vat = vatCode("VAT18", "18");
        taxAdmin.updateSettings(admin, new TaxCommands.Settings(false, "PER_LINE", vat, null, null), id());
    }

    /** A standard sales/purchase code with one component at {@code rate} % from 2020-01-01. */
    String vatCode(String code, String rate) {
        return str(
                taxAdmin.createCode(
                        admin,
                        new TaxCommands.Code(
                                code,
                                code + " tax",
                                "BOTH",
                                "STANDARD",
                                null,
                                null,
                                List.of(new TaxCommands.Component("VAT", false, "2020-01-01", bd(rate)))),
                        id()),
                "id");
    }

    static SalesCommands.Line line(String product, String quantity, String price) {
        return new SalesCommands.Line(null, product, bd(quantity), bd(price), null);
    }

    /** A confirmed sales order of {@code customerId}; returns its id. */
    String order(String customerId, SalesCommands.Line... lines) {
        String so = str(
                sales.create(
                        salesRep,
                        new SalesCommands.Order(
                                customerId, "PO-1", today.plusDays(5).toString(), "", Arrays.asList(lines)),
                        id()),
                "id");
        sales.confirm(salesRep, so, id());
        return so;
    }

    /** Dispatches {@code quantity} of order line {@code lineNo} from a fresh released lot; returns the delivery id. */
    String deliver(String so, int lineNo, String quantity, String reference) {
        var line = row(
                "SELECT id,product_id FROM sales_order_lines WHERE tenant_id=? AND sales_order_id=? AND line_no=?",
                t,
                so,
                lineNo);
        String lot = openingStock(admin, str(line, "product_id"), finished, quantity, "10");
        sales.dispatchLine(
                warehouse,
                so,
                str(line, "id"),
                new SalesCommands.DispatchLine(reference, List.of(new SalesCommands.Allocation(lot, bd(quantity)))),
                id());
        return str(row("SELECT id FROM deliveries WHERE tenant_id=? AND reference=?", t, reference), "id");
    }

    /** A delivery of {@code quantity} bottles at {@code price} to {@code customerId} (its own order). */
    String delivered(String customerId, String quantity, String price, String reference) {
        return deliver(order(customerId, line(bottle, quantity, price)), 1, quantity, reference);
    }

    static ReceivablesCommands.InvoiceLine dl(String deliveryId) {
        return new ReceivablesCommands.InvoiceLine(deliveryId, null, null, null, null, null, null, null);
    }

    static ReceivablesCommands.InvoiceLine dl(String deliveryId, String price) {
        return new ReceivablesCommands.InvoiceLine(deliveryId, null, null, null, bd(price), null, null, null);
    }

    static ReceivablesCommands.InvoiceLine charge(String description, String quantity, String price, String account) {
        return new ReceivablesCommands.InvoiceLine(
                null, description, bd(quantity), "ea", bd(price), null, null, account);
    }

    static ReceivablesCommands.InvoiceLine charge(
            String description, String quantity, String price, String account, String taxCode) {
        return new ReceivablesCommands.InvoiceLine(
                null, description, bd(quantity), "ea", bd(price), null, taxCode, account);
    }

    ReceivablesCommands.Invoice body(String customerId, LocalDate date, ReceivablesCommands.InvoiceLine... lines) {
        return new ReceivablesCommands.Invoice(customerId, date.toString(), null, "CUST-REF", "", List.of(lines));
    }

    /** A draft by {@code who}; returns its id. */
    String draft(Actor who, String customerId, LocalDate date, ReceivablesCommands.InvoiceLine... lines) {
        return str(invoices.create(who, body(customerId, date, lines), id()), "id");
    }

    /** A draft by {@link #finance}, posted by {@link #finance}; returns its id. */
    String posted(String customerId, LocalDate date, ReceivablesCommands.InvoiceLine... lines) {
        String id = draft(finance, customerId, date, lines);
        invoices.post(finance, id, id());
        return id;
    }

    Map<String, Object> invoice(String id) {
        return row("SELECT * FROM customer_invoices WHERE tenant_id=? AND id=?", t, id);
    }

    String statusOf(String invoiceId) {
        return str(invoice(invoiceId), "status");
    }

    BigDecimal open(String invoiceId) {
        return dec(invoice(invoiceId).get("open_amount"));
    }

    /** Records a receipt of {@code amount} on {@code date}; {@code allocations} null = oldest first. */
    Map<String, Object> receive(
            String customerId, LocalDate date, String amount, List<ReceivablesCommands.Allocation> allocations) {
        return receipts.record(
                finance,
                new ReceivablesCommands.Receipt(
                        customerId,
                        date.toString(),
                        bd(amount),
                        "BANK_TRANSFER",
                        null,
                        "TT-" + id().substring(0, 8),
                        "",
                        allocations),
                id());
    }

    static ReceivablesCommands.Allocation alloc(String invoiceId, String amount) {
        return new ReceivablesCommands.Allocation(invoiceId, bd(amount));
    }

    /** Debits minus credits of {@code account} for the tenant (optionally only entries posted on or before a date). */
    BigDecimal balance(String account) {
        return decimal(
                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account=?", t, account);
    }

    BigDecimal balance(String account, LocalDate asOf) {
        return decimal(
                "SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id WHERE l.tenant_id=? AND l.account=? AND e.posting_date<=?",
                t,
                account,
                asOf);
    }

    /** Net movement of {@code account} in the entries with {@code reference}. */
    BigDecimal movement(String account, String reference) {
        return decimal(
                "SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id WHERE l.tenant_id=? AND l.account=? AND e.reference=?",
                t,
                account,
                reference);
    }

    BigDecimal journalImbalance() {
        return decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", t);
    }

    BigDecimal openBalance(String customerId) {
        return decimal("SELECT customer_open_balance(?,?)", t, customerId);
    }

    /** An INCOME account under the INCOME header (for charge lines). */
    void incomeAccount(String code) {
        update(
                "INSERT INTO gl_accounts(id,tenant_id,code,name,type,parent_id) VALUES(?,?,?,?,'INCOME',(SELECT id FROM gl_accounts WHERE tenant_id=? AND code='INCOME'))",
                id(),
                t,
                code,
                code,
                t);
    }

    void closePeriodThrough(LocalDate end) {
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t, end);
    }
}
