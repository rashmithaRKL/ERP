package lk.dexlanka.erp.dunning;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.InvoiceService;
import lk.dexlanka.erp.receivables.ReceiptService;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Shared fixture for the V47 dunning tests: a tenant (default levels from the tenant trigger) with ADMIN, FINANCE,
 * SALES, PLANNER and VIEWER users, an 18 % VAT code as the default sales code, and helpers that post overdue charge
 * invoices and receipts through the real receivables commands. {@link #testLevels()} replaces the default levels with
 * 7 days (minimum 100), 21 days (minimum 1,000) and 45 days (minimum 5,000, credit hold).
 */
abstract class DunningFixture extends IntegrationTestBase {
    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    InvoiceService invoices;

    @Autowired
    ReceiptService receipts;

    @Autowired
    DunningService dunning;

    @Autowired
    DunningQuery query;

    TestTenant tenant;
    String t;
    Actor admin, finance, salesRep, planner, viewer;
    LocalDate today;

    @BeforeEach
    void dunningFixture() {
        tenant = createTenant("Dunning fixture");
        t = tenant.id();
        admin = createUser(t, "ADMIN");
        finance = createUser(t, "FINANCE");
        salesRep = createUser(t, "SALES");
        planner = createUser(t, "PLANNER");
        viewer = createUser(t, "VIEWER");
        today = Store.today();
        String vat = str(
                taxAdmin.createCode(
                        admin,
                        new TaxCommands.Code(
                                "VAT18",
                                "VAT 18 %",
                                "BOTH",
                                "STANDARD",
                                null,
                                null,
                                List.of(new TaxCommands.Component("VAT", false, "2020-01-01", bd("18")))),
                        id()),
                "id");
        taxAdmin.updateSettings(admin, new TaxCommands.Settings(false, "PER_LINE", vat, null, null), id());
    }

    /** A new customer of the fixture tenant; returns its id. */
    String customer(String name) {
        String id = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days,email) VALUES(?,?,?,'CUSTOMER',30,?)",
                id,
                t,
                name,
                "accounts@" + id.substring(0, 8) + ".example.test");
        return id;
    }

    /**
     * A posted charge invoice of {@code customer} dated and due {@code days} days ago, net {@code net} plus 18 % VAT;
     * returns its id.
     */
    String overdue(String customer, int days, String net) {
        LocalDate due = today.minusDays(days);
        String id = str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(
                                customer,
                                due.toString(),
                                due.toString(),
                                "PO-" + days,
                                "",
                                List.of(new ReceivablesCommands.InvoiceLine(
                                        null, "Service " + days, bd("1"), "ea", bd(net), null, null, null))),
                        id()),
                "id");
        invoices.post(finance, id, id());
        return id;
    }

    BigDecimal open(String invoice) {
        return decimal("SELECT open_amount FROM customer_invoices WHERE tenant_id=? AND id=?", t, invoice);
    }

    /** A receipt of {@code amount} today allocated to {@code invoice}; returns the receipt id. */
    String pay(String customer, String invoice, String amount) {
        return str(
                receipts.record(
                        finance,
                        new ReceivablesCommands.Receipt(
                                customer,
                                today.toString(),
                                bd(amount),
                                "BANK_TRANSFER",
                                null,
                                "TT-" + id().substring(0, 8),
                                "",
                                List.of(new ReceivablesCommands.Allocation(invoice, bd(amount)))),
                        id()),
                "id");
    }

    static DunningCommands.Level level(String name, int days, String min, boolean hold) {
        return new DunningCommands.Level(
                null,
                name,
                days,
                bd(min),
                name + " for {{customer}}",
                "Dear {{customer}},\n{{invoices}}\nTotal {{total}} as of {{date}}.\n{{company}}",
                hold);
    }

    void testLevels() {
        dunning.saveLevels(
                finance,
                new DunningCommands.Levels(List.of(
                        level("Reminder", 7, "100", false),
                        level("Second", 21, "1000", false),
                        level("Final", 45, "5000", true))),
                id());
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> list(Map<String, Object> map, String key) {
        return (List<Map<String, Object>>) map.get(key);
    }

    /** The proposed customer rows of a preview as of {@code asOf}. */
    List<Map<String, Object>> proposed(LocalDate asOf) {
        return list(query.preview(finance, asOf.toString()), "customers");
    }

    /** The proposed row of {@code customer} as of today, or null. */
    Map<String, Object> proposal(String customer) {
        return proposed(today).stream()
                .filter(r -> customer.equals(r.get("customer_id")))
                .findFirst()
                .orElse(null);
    }

    /** The held-back row of {@code customer} as of today, or null. */
    Map<String, Object> heldBack(String customer) {
        return list(query.preview(finance, today.toString()), "held_back").stream()
                .filter(r -> customer.equals(r.get("customer_id")))
                .findFirst()
                .orElse(null);
    }

    Map<String, Object> issue(Actor who, LocalDate asOf, String... customers) {
        return dunning.issue(who, new DunningCommands.Issue(asOf.toString(), List.of(customers), null), id());
    }

    static int number(Object value) {
        return ((Number) value).intValue();
    }
}
